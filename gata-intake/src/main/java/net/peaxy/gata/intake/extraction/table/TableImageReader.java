package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.enrichment.image.ImageDescriber;
import net.peaxy.gata.intake.llm.JsonSchema;
import net.peaxy.gata.intake.llm.LlmCallOptions;
import net.peaxy.gata.intake.llm.LlmService;
import net.peaxy.gata.intake.llm.ModelServerLimiter;
import net.peaxy.gata.intake.llm.PromptVersion;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

/**
 * Reads one table page from its image with the vision model and returns the grid as printed.
 *
 * <p>Works on bytes and context only, like {@link ImageDescriber}:
 * step 310 loads and turns the image, calls this, and stores the result.
 *
 * <p><b>Same grid as MinerU.</b> The model is asked for the page exactly as MinerU's HTML would
 * give it: header rows included, a cell spanning rows repeated in each, a cell spanning columns in
 * its first column with the others empty. Step 320 then puts the page into the table as if MinerU
 * had read it, and {@link TableNormalizer} does the same repairs on it (header reprints, rows cut
 * by the page break, merged cells carried down) with no code of its own for re-extracted pages.
 *
 * <p><b>Known columns.</b> A page whose table's column names are known (a continuation page, or
 * every page of a table whose MinerU header is readable) gets the names and count in the prompt,
 * and a schema whose rows have exactly that many cells ({@link #schema(int)}). Without the names the model splits columns by what it sees on that page
 * alone, and a page whose first column happens to be empty comes back one column short. Without
 * the fixed width a page that prints more values side by side than the first page (the HMI
 * controls tables print one image per display variation, three on one page and six on the next)
 * comes back wider and is rejected. llama.cpp and vLLM enforce the width while generating, and the
 * prompt says where the extra values go: in the one column they belong to, separated by " / ".
 * The fixed width also ends a repetition loop at the row's last cell instead of at max-tokens.
 *
 * <p><b>Checks.</b> On a first page the schema cannot say that every row has the same length, so
 * {@link #tidy} checks it after the call: short rows are filled with empty cells on the right,
 * because models drop trailing empty cells, but a page where fewer than
 * {@value #MIN_FULL_WIDTH_SHARE} of the rows have the full width, or a row has text beyond it, is
 * rejected: shifted values in a parts list are worse than a page without rows. So is a page with
 * more than {@value #MAX_ILLEGIBLE_SHARE} of its filled cells marked illegible.
 *
 * <p><b>Retries.</b> A cut-off output or a rejected grid is tried once more with a new seed and a
 * temperature of at least {@value #RETRY_MIN_TEMPERATURE}, because both usually belong to one
 * sampling path. The second result is final.
 *
 * <p><b>Concurrency.</b> A page holds one permit of the vision server for its call and its retry
 * ({@link LlmService#withPermit}); the permits belong to the server ({@link ModelServerLimiter}) and
 * are shared fairly with image descriptions and every other call to it.
 */
@Service
@EnableConfigurationProperties(TableReextractionProperties.class)
public class TableImageReader {

    private static final Logger LOG = LoggerFactory.getLogger(TableImageReader.class);

    /** Most rows of one page: the densest parts lists print about 60. */
    static final int MAX_ROWS = 150;
    static final int MAX_COLUMNS = 30;
    static final int MAX_CELL = 300;
    static final String ILLEGIBLE = "[illegible]";
    static final double MAX_ILLEGIBLE_SHARE = 0.2;
    static final double MIN_FULL_WIDTH_SHARE = 0.8;
    static final double RETRY_MIN_TEMPERATURE = 0.7;

    static final String SYSTEM_PROMPT = """
            You copy tables from images of technical documents into a grid of cells. The grid is \
            stored and searched, so every value must be exactly as printed.

            Rules:
            - One array per printed row, from top to bottom, header rows included, as they appear on \
            this image. Leave out the caption, page numbers, and notes printed outside the table.
            - One string per column, from left to right. Every row has the same number of cells.
            - A cell that spans several rows: write its text in each row it covers.
            - A cell that spans several columns: write its text in the first column it covers and "" \
            in the others.
            - An empty cell is "".
            - Copy part numbers, codes, values, and units character by character. Do not correct, \
            complete, or translate anything. Join the lines of a cell with one space.
            - A cell you cannot read is "[illegible]". Never guess.
            """;

    private static final String USER_PROMPT = """
            Document: %s
            Section: %s
            Caption: %s
            Page: %s
            %s

            Return JSON with rows: the grid, one array of cell strings per printed row.
            """;

    private static final String KNOWN_COLUMNS = """
            This page is part of a table with %d columns: %s
            Use these %d columns in this order, exactly %d cells in every row. If the page prints \
            several values side by side under one of these columns (for example several display \
            variations of one indicator), write them all in that column's cell, separated by " / ". \
            If the page prints the header again, copy it as the first rows.""";

    private static final String UNKNOWN_COLUMNS = "Take the columns from the table's header on this image.";

    record Answer(List<List<String>> rows) {
        Answer {
            rows = rows == null ? List.of() : rows;
        }
    }

    /**
     * The response schema: rows of up to {@value #MAX_COLUMNS} cells for a page whose header names
     * the columns, rows of exactly {@code columns} cells for a page whose column names are known.
     *
     * @param columns the table's column count when its names are known; 0 when the page's own header decides
     */
    static JsonSchema schema(int columns) {
        Map<String, Object> cell = Map.of("type", "string", "maxLength", MAX_CELL);
        Map<String, Object> row = columns > 0
                ? Map.of("type", "array", "minItems", columns, "maxItems", columns, "items", cell)
                : Map.of("type", "array", "maxItems", MAX_COLUMNS, "items", cell);
        return new JsonSchema("table_grid", Map.of(
                "type", "object",
                "additionalProperties", false,
                "required", List.of("rows"),
                "properties", Map.of("rows", Map.of("type", "array", "maxItems", MAX_ROWS, "items", row))));
    }

    /** The schema of a page whose own header names the columns. */
    static final JsonSchema SCHEMA = schema(0);

    /**
     * Fingerprint of the prompts and both schema shapes, stored with every page read; declared
     * after them. The fixed-width shape is fingerprinted with one column, because the width varies
     * by table while the shape does not.
     */
    public static final String PROMPT_VERSION = PromptVersion.of(SYSTEM_PROMPT, USER_PROMPT + KNOWN_COLUMNS
            + UNKNOWN_COLUMNS, schema(0).schema(), schema(1).schema());

    private static final String NONE = "(none)";
    private static final Pattern SPACES = Pattern.compile("\\s+");

    /**
     * What the prompt says about the page.
     *
     * @param columns the table's column names for a continuation page; empty when the page's own
     *                header names them
     */
    public record Context(String document, @Nullable String sectionPath, @Nullable String caption,
                          @Nullable String page, List<String> columns) {
        public Context {
            columns = List.copyOf(columns);
        }
    }

    /** The result of reading one page. */
    public sealed interface Outcome {

        String model();

        long durationMs();

        /**
         * @param rows           the grid, every row {@code columns} cells long
         * @param illegibleCells cells marked [illegible]
         * @param paddedRows     rows filled with empty cells on the right
         */
        record Read(List<List<String>> rows, int columns, int illegibleCells, int paddedRows, String model,
                    long durationMs) implements Outcome {
            public Read {
                rows = rows.stream().map(List::copyOf).toList();
            }
        }

        /**
         * @param outputTokens tokens generated before a cut-off; null for other failures
         * @param calls        the calls that failed, in order (a first try and its retry), stored in
         *                     gata_llm_failures with the page
         */
        record Failed(String error, String model, long durationMs, @Nullable Integer outputTokens,
                      List<FailedCall> calls) implements Outcome {
            public Failed {
                calls = List.copyOf(calls);
            }

            /** A failure without recorded calls: a grid check, or a test. */
            public Failed(String error, String model, long durationMs, @Nullable Integer outputTokens) {
                this(error, model, durationMs, outputTokens, List.of());
            }
        }
    }

    private final LlmService llm;
    private final TableReextractionProperties props;

    public TableImageReader(LlmService llm, TableReextractionProperties props) {
        this.llm = llm;
        this.props = props;
    }

    /** Model that reads pages now, to compare with the model stored on an extraction. */
    public String model() {
        return llm.visionModel();
    }

    /**
     * @throws LlmException.Unavailable when the vision server is down, which stops the step with Retry
     * @throws IllegalArgumentException when the image is empty, too large, or not an image type
     */
    public Outcome read(byte[] image, String mimeType, Context context) {
        String prompt = userPrompt(context);
        JsonSchema schema = schema(context.columns().size());
        return llm.withPermit(LlmService.Role.VISION, () -> {
            // Timed after the permit, so durationMs is the model's time, not time spent queued.
            long start = System.nanoTime();
            LlmCallOptions options = LlmCallOptions.maxTokens(props.maxTokens());
            Outcome first = attempt(prompt, schema, image, mimeType, options, context.columns().size(), start);
            if (first instanceof Outcome.Read) {
                return first;
            }
            LOG.info("Table page {} not read ({}); retrying with another seed", context.page(),
                    ((Outcome.Failed) first).error());
            Outcome second = attempt(prompt, schema, image, mimeType,
                    options.retry(ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE), RETRY_MIN_TEMPERATURE),
                    context.columns().size(), start);
            if (second instanceof Outcome.Failed f) {
                List<FailedCall> calls = new ArrayList<>(((Outcome.Failed) first).calls());
                calls.addAll(f.calls());
                return new Outcome.Failed(f.error() + " (also after a retry with another seed)", f.model(),
                        f.durationMs(), f.outputTokens(), calls);
            }
            return second;
        });
    }

    /**
     * One call and its grid. A failed call is kept with the failure: a rejected answer as its kind,
     * and a well-formed answer whose grid fails the checks of {@link #tidy} as NO_USABLE_ANSWER, so
     * the rows the model wrote can be looked at.
     */
    private Outcome attempt(String prompt, JsonSchema schema, byte[] image, String mimeType, LlmCallOptions options,
                            int expectedColumns, long start) {
        try {
            LlmService.Completion<Answer> answer = llm.describeImageJsonCompletion(SYSTEM_PROMPT, prompt, image,
                    mimeType, schema, Answer.class, options);
            Outcome outcome = tidy(answer.value().rows(), expectedColumns, llm.visionModel(), elapsedMs(start));
            if (outcome instanceof Outcome.Failed f && answer.call() != null) {
                return new Outcome.Failed(f.error(), f.model(), f.durationMs(), f.outputTokens(), List.of(
                        new FailedCall(FailedCall.Kind.NO_USABLE_ANSWER, f.error(), answer.call())));
            }
            return outcome;
        } catch (LlmException.Rejected unusable) {
            Integer tokens = unusable instanceof LlmException.Truncated t ? t.outputTokens() : null;
            List<FailedCall> calls = new ArrayList<>(1);
            FailedCall.add(calls, unusable);
            return new Outcome.Failed(unusable.getMessage(), llm.visionModel(), elapsedMs(start), tokens, calls);
        }
    }

    /**
     * The model's rows as a rectangular grid, or why they cannot be one: cells stripped and their
     * whitespace collapsed, empty rows dropped, empty cells beyond the width dropped, short rows
     * filled on the right.
     *
     * @param expectedColumns the table's column count for a continuation page; 0 to take the most
     *                        common row length
     */
    static Outcome tidy(List<List<String>> raw, int expectedColumns, String model, long durationMs) {
        List<List<String>> rows = new ArrayList<>();
        for (List<String> row : raw) {
            List<String> cells = row.stream().map(c -> c == null ? "" : SPACES.matcher(c).replaceAll(" ").strip()).toList();
            if (cells.stream().anyMatch(c -> !c.isEmpty())) {
                rows.add(cells);
            }
        }
        if (rows.isEmpty()) {
            return new Outcome.Failed("No rows read", model, durationMs, null);
        }
        int width = expectedColumns > 0 ? expectedColumns : mostCommonLength(rows);
        // A row's text ends at its last filled cell; empty cells after it are not columns.
        long wider = rows.stream().filter(r -> textLength(r) > width).count();
        if (wider > 0) {
            return new Outcome.Failed("%d of %d rows have text beyond %d columns".formatted(wider, rows.size(), width),
                    model, durationMs, null);
        }
        // Rows the model wrote at full width count as full even when their last cells are empty,
        // as a parts list's last column often is.
        long full = rows.stream().filter(r -> r.size() >= width).count();
        if (full < rows.size() * MIN_FULL_WIDTH_SHARE) {
            return new Outcome.Failed("Only %d of %d rows have %d cells".formatted(full, rows.size(), width),
                    model, durationMs, null);
        }
        List<List<String>> grid = new ArrayList<>(rows.size());
        int padded = 0;
        for (List<String> r : rows) {
            List<String> cells = new ArrayList<>(r.subList(0, Math.min(r.size(), width)));
            if (cells.size() < width) {
                padded++;
                while (cells.size() < width) {
                    cells.add("");
                }
            }
            grid.add(cells);
        }
        long filledCells = grid.stream().flatMap(List::stream).filter(c -> !c.isEmpty()).count();
        int illegible = (int) grid.stream().flatMap(List::stream).filter(ILLEGIBLE::equalsIgnoreCase).count();
        if (illegible > filledCells * MAX_ILLEGIBLE_SHARE) {
            return new Outcome.Failed("%d of %d filled cells are illegible".formatted(illegible, filledCells),
                    model, durationMs, null);
        }
        return new Outcome.Read(grid, width, illegible, padded, model, durationMs);
    }

    /** Cells up to and including the last filled one. */
    static int textLength(List<String> cells) {
        int end = cells.size();
        while (end > 0 && cells.get(end - 1).isEmpty()) {
            end--;
        }
        return end;
    }

    /** The row length the model wrote most often; the longer one on a tie. */
    static int mostCommonLength(List<List<String>> rows) {
        Map<Integer, Integer> counts = new HashMap<>();
        rows.forEach(r -> counts.merge(r.size(), 1, Integer::sum));
        return counts.entrySet().stream()
                .max(Map.Entry.<Integer, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                .orElseThrow()
                .getKey();
    }

    String userPrompt(Context c) {
        int n = c.columns().size();
        String columns = n == 0 ? UNKNOWN_COLUMNS : KNOWN_COLUMNS.formatted(n, String.join(" | ", c.columns()), n, n);
        return USER_PROMPT.formatted(orNone(c.document()), orNone(c.sectionPath()), orNone(c.caption()),
                orNone(c.page()), columns);
    }

    private static String orNone(@Nullable String s) {
        return s == null || s.isBlank() ? NONE : s.strip();
    }

    private static long elapsedMs(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
