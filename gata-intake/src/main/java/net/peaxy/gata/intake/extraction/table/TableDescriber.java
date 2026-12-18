package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.llm.LlmCallOptions;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.llm.LlmService;
import net.peaxy.gata.intake.llm.PromptVersion;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * Describes one normalized table with the chat model and returns structured output.
 *
 * <p>Works on the table and its context only; it reads neither the object store nor the database,
 * so it can be tested and used on its own. Step 320 builds the input and stores the result.
 *
 * <p>The model sees the caption, where the table is, the headings printed over its columns
 * ({@link NormalizedTable#titles()}), its columns, its size, and its first rows
 * ({@code gata.extraction.table.max-prompt-rows}), with long cells cut. That is enough to say what
 * a table is for; the rows themselves reach retrieval through the row chunks, not through the
 * description, so describing every row would cost tokens and add nothing.
 *
 * <p><b>Concurrency.</b> Model calls pass through one fair semaphore of
 * gata.extraction.table.max-concurrent-calls permits, shared by every run because this is a
 * singleton, so the chat server never sees more table requests than it serves in parallel.
 *
 * <p><b>Repetition loops.</b> Chat models, Gemma 4 among them, sometimes repeat themselves until
 * the output limit under constrained decoding, even for a small table. Three things bound that:
 * the schema's length limits ({@link TableDescription}), a max-tokens of its own
 * (gata.extraction.table.max-tokens) just above the longest answer those limits allow, and one
 * retry when the output is cut off anyway, with a new seed and a temperature of at least
 * {@value #RETRY_MIN_TEMPERATURE}, because a loop belongs to one sampling path. A second cut-off is
 * the table's failure: a {@link Failure}, with the time both calls took and the tokens the last one
 * generated, so the cost of a loop shows in gata_tables.
 *
 * <p><b>Failed calls.</b> A {@link Failure} carries every call that failed for the table, in order,
 * for gata_llm_failures: a cut-off and its failed retry are two. A cut-off whose retry succeeds
 * gives a Result, and the cut-off is not kept.
 */
@Service
@EnableConfigurationProperties(TableDescriptionProperties.class)
public class TableDescriber {

    private static final Logger LOG = LoggerFactory.getLogger(TableDescriber.class);

    static final String SYSTEM_PROMPT = """
            You describe tables taken from technical documents such as equipment manuals, parts \
            catalogs, specifications, and procedures. Your output is stored and searched, so people \
            can find the table by what it is about, and a chat assistant reads it to understand the \
            table's columns before answering from its rows.

            Rules:
            - Describe only what the caption, the location, the columns, and the rows show. Do not \
            add facts about the equipment that the table does not state.
            - Copy part numbers, codes, values, and units exactly.
            - Explain abbreviated column names (for example IND, UOC, MFR CODE) as the rows use them.
            - Write in the language of the table.
            """;

    private static final String USER_PROMPT = """
            Document: %s
            Section: %s
            Pages: %s
            Caption: %s
            Headings over the columns: %s
            Size: %d rows, %d columns%s

            %s

            Return JSON with:
            - kind: the closest table type. A list of parts with part numbers and quantities is \
            PARTS_LIST, whatever its caption calls it; FORM is only a blank form to fill in.
            - title: a short label for the table, at most 12 words, without the table's number \
            ("Table 7-246").
            - purpose: one sentence on what the table is for, such as which equipment it covers and \
            what a reader uses it to find.
            - summary: 2 to 4 sentences (at most 1000 characters) on what the table lists and its \
            scope, naming the main items, systems, or value ranges. Do not list the rows.
            - columns: for each column shown above, once and in order, its name as printed and what \
            its values mean in a short phrase.
            - keyTerms: equipment names, systems, assemblies, and codes the table is about, at most 15.
            """;

    /**
     * Fingerprint of the prompts and the response schema, reported by GET /api/v1/version. It
     * changes whenever any of them changes (see {@link PromptVersion}). Declared after the prompts,
     * because static fields are initialized in textual order.
     * The row and cell limits (gata.extraction.table.*) are configuration and not part of it.
     */
    public static final String PROMPT_VERSION = PromptVersion.of(SYSTEM_PROMPT, USER_PROMPT, TableDescription.SCHEMA.schema());

    private static final String NONE = "(none)";

    /** Temperature floor of the retry after a cut-off: greedy decoding would take the same path again. */
    static final double RETRY_MIN_TEMPERATURE = 0.7;

    /** What describing one table gave: a description, or a model answer that could not be used. */
    public sealed interface Outcome permits Result, Failure {
    }

    /** One description and how it was made. */
    public record Result(TableDescription description, String model, long durationMs) implements Outcome {
    }

    /**
     * A model answer that could not be used (cut off at max-tokens, invalid JSON).
     *
     * @param durationMs   time spent in the model calls, the retry after a cut-off included
     * @param outputTokens tokens the model generated in its last call, when the server reported them
     * @param calls        the calls that failed, in order, to be stored with the failed table
     */
    public record Failure(String error, String model, long durationMs, @Nullable Integer outputTokens,
                          List<FailedCall> calls) implements Outcome {

        public Failure {
            calls = List.copyOf(calls);
        }

        /** A failure without recorded calls, for tests. */
        public Failure(String error, String model, long durationMs, @Nullable Integer outputTokens) {
            this(error, model, durationMs, outputTokens, List.of());
        }
    }

    /**
     * What the model is told about a table.
     *
     * @param documentTitle file name without extension, or the document's title
     * @param pages         printed page labels of the table's parts
     */
    public record Input(String documentTitle, @Nullable String sectionPath, @Nullable String caption,
                        List<String> pages, NormalizedTable table) {
    }

    private final LlmService llm;
    private final TableDescriptionProperties props;
    /** Fair, so tables are described in the order they started waiting, across runs. */
    private final Semaphore calls;

    public TableDescriber(LlmService llm, TableDescriptionProperties props) {
        this.llm = llm;
        this.props = props;
        this.calls = new Semaphore(props.maxConcurrentCalls(), true);
    }

    /**
     * @return the description; a {@link Failure} when the model's answer is unusable
     * @throws LlmException.Unavailable when the model server is unavailable
     * @throws IllegalArgumentException        when the table has no rows
     * @throws CancellationException           when the thread is interrupted while waiting for a permit,
     *                                         as step 320 does when it stops the remaining tables
     */
    public Outcome describe(Input input) {
        if (input.table().rows().isEmpty()) {
            throw new IllegalArgumentException("Table has no rows to describe");
        }
        String prompt = userPrompt(input, props.maxPromptRows(), props.maxCellChars());
        try {
            calls.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Interrupted while waiting for a chat call");
        }
        try {
            // Timed after the permit, so durationMs is the model's time, not time spent queued.
            long start = System.nanoTime();
            LlmCallOptions options = LlmCallOptions.maxTokens(props.maxTokens());
            List<FailedCall> failed = new ArrayList<>(2);
            TableDescription description;
            try {
                description = llm.chatJson(SYSTEM_PROMPT, prompt, TableDescription.SCHEMA, TableDescription.class, options);
            } catch (LlmException.Truncated cutOff) {
                FailedCall.add(failed, cutOff);
                LOG.info("Description of table '{}' cut off at {} tokens; retrying with another seed",
                        input.caption(), props.maxTokens());
                try {
                    description = llm.chatJson(SYSTEM_PROMPT, prompt, TableDescription.SCHEMA, TableDescription.class,
                            options.retry(ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE), RETRY_MIN_TEMPERATURE));
                } catch (LlmException.Rejected again) {
                    FailedCall.add(failed, again);
                    String error = again instanceof LlmException.Truncated
                            ? again.getMessage() + " (also after a retry with another seed)" : again.getMessage();
                    return new Failure(error, llm.chatModel(), elapsed(start), tokens(again), failed);
                }
            } catch (LlmException.Rejected unusable) {
                FailedCall.add(failed, unusable);
                return new Failure(unusable.getMessage(), llm.chatModel(), elapsed(start), tokens(unusable), failed);
            }
            long durationMs = elapsed(start);
            LOG.debug("Described table '{}' as {} in {} ms", input.caption(), description.kind(), durationMs);
            return new Result(description, llm.chatModel(), durationMs);
        } finally {
            calls.release();
        }
    }

    /** Chat model descriptions are written with now, to compare with the model stored on a row. */
    public String model() {
        return llm.chatModel();
    }

    static String userPrompt(Input in, int maxRows, int maxCellChars) {
        NormalizedTable t = in.table();
        int shown = Math.min(maxRows, t.rows().size());
        String more = shown < t.rows().size()
                ? "; the first %d rows are shown".formatted(shown)
                : "";
        StringBuilder grid = new StringBuilder();
        grid.append(line(t.columns(), maxCellChars)).append('\n');
        grid.append(t.columns().stream().map(c -> "---").collect(Collectors.joining(" | ", "| ", " |"))).append('\n');
        t.rows().stream().limit(shown).forEach(r -> grid.append(line(r.cells(), maxCellChars)).append('\n'));
        return USER_PROMPT.formatted(
                orNone(in.documentTitle()),
                orNone(in.sectionPath()),
                in.pages().isEmpty() ? NONE : in.pages().size() == 1 ? in.pages().getFirst()
                        : in.pages().getFirst() + " to " + in.pages().getLast(),
                orNone(in.caption()),
                t.titles().isEmpty() ? NONE : String.join("; ", t.titles()),
                t.rows().size(), t.columns().size(), more,
                grid.toString().strip());
    }

    /** One table line; pipes inside cells would break the grid, so they become slashes. */
    private static String line(List<String> cells, int maxCellChars) {
        return cells.stream()
                .map(c -> truncate(c.replace('|', '/').replace('\n', ' ').strip(), maxCellChars))
                .collect(Collectors.joining(" | ", "| ", " |"));
    }

    private static String orNone(@Nullable String s) {
        return s == null || s.isBlank() ? NONE : s.strip();
    }

    /** Cuts at the last space before the limit, so a cell never ends in half a part number. */
    static String truncate(String s, int max) {
        if (s.length() <= max) {
            return s;
        }
        int cut = s.lastIndexOf(' ', max);
        return (cut > max / 2 ? s.substring(0, cut) : s.substring(0, max)) + " ...";
    }

    private static @Nullable Integer tokens(LlmException.Rejected e) {
        return e instanceof LlmException.Truncated t ? t.outputTokens() : null;
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
