package local.kdt.gata.extraction.table;

import local.kdt.gata.llm.JsonSchema;
import local.kdt.gata.llm.LlmCallOptions;
import local.kdt.gata.llm.LlmException;
import local.kdt.gata.llm.LlmService;
import local.kdt.gata.llm.PromptVersion;
import local.kdt.gata.llm.VisionCallLimiter;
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
 * <p>Works on bytes and context only, like {@link local.kdt.gata.enrichment.image.ImageDescriber}:
 * step 26 loads and turns the image, calls this, and stores the result.
 *
 * <p><b>Same grid as MinerU.</b> The model is asked for the page exactly as MinerU's HTML would
 * give it: header rows included, a cell spanning rows repeated in each, a cell spanning columns in
 * its first column with the others empty. Step 27 then puts the page into the table as if MinerU
 * had read it, and {@link TableNormalizer} does the same repairs on it (header reprints, rows cut
 * by the page break, merged cells carried down) with no code of its own for re-extracted pages.
 *
 * <p><b>Continuation pages.</b> A page that continues a table gets the table's column names and
 * count in the prompt. Without them the model splits columns by what it sees on that page alone,
 * and a page whose first column happens to be empty comes back one column short, which the
 * normalizer would report as a ColumnMismatch.
 *
 * <p><b>Checks.</b> The schema cannot say that every row has the same length, so {@link #tidy}
 * checks it after the call: short rows are filled with empty cells on the right, because models
 * drop trailing empty cells, but a page where fewer than {@value #MIN_FULL_WIDTH_SHARE} of the rows
 * have the full width, or a row has text beyond it, is rejected: shifted values in a parts list are
 * worse than a page without rows. So is a page with more than {@value #MAX_ILLEGIBLE_SHARE} of its
 * filled cells marked illegible.
 *
 * <p><b>Retries.</b> A cut-off output or a rejected grid is tried once more with a new seed and a
 * temperature of at least {@value #RETRY_MIN_TEMPERATURE}, because both usually belong to one
 * sampling path. The second result is final.
 *
 * <p><b>Concurrency.</b> Calls go through {@link VisionCallLimiter}, the one limit shared with image
 * descriptions, holding the permit for the retry.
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
            This page continues a table with %d columns: %s
            Use these %d columns in this order. If the page prints the header again, copy it as the \
            first rows.""";

    private static final String UNKNOWN_COLUMNS = "Take the columns from the table's header on this image.";

    record Answer(List<List<String>> rows) {
        Answer {
            rows = rows == null ? List.of() : rows;
        }
    }

    static final JsonSchema SCHEMA = new JsonSchema("table_grid", Map.of(
            "type", "object",
            "additionalProperties", false,
            "required", List.of("rows"),
            "properties", Map.of(
                    "rows", Map.of("type", "array", "maxItems", MAX_ROWS,
                            "items", Map.of("type", "array", "maxItems", MAX_COLUMNS,
                                    "items", Map.of("type", "string", "maxLength", MAX_CELL))))));

    /** Fingerprint of the prompts and schema, stored with every page read; declared after them. */
    public static final String PROMPT_VERSION = PromptVersion.of(SYSTEM_PROMPT, USER_PROMPT + KNOWN_COLUMNS
            + UNKNOWN_COLUMNS, SCHEMA.schema());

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

        /** @param outputTokens tokens generated before a cut-off; null for other failures */
        record Failed(String error, String model, long durationMs, @Nullable Integer outputTokens) implements Outcome {
        }
    }

    private final LlmService llm;
    private final VisionCallLimiter limiter;
    private final TableReextractionProperties props;

    public TableImageReader(LlmService llm, VisionCallLimiter limiter, TableReextractionProperties props) {
        this.llm = llm;
        this.limiter = limiter;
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
        return limiter.call(() -> {
            // Timed after the permit, so durationMs is the model's time, not time spent queued.
            long start = System.nanoTime();
            LlmCallOptions options = LlmCallOptions.maxTokens(props.maxTokens());
            Outcome first = attempt(prompt, image, mimeType, options, context.columns().size(), start);
            if (first instanceof Outcome.Read) {
                return first;
            }
            LOG.info("Table page {} not read ({}); retrying with another seed", context.page(),
                    ((Outcome.Failed) first).error());
            Outcome second = attempt(prompt, image, mimeType,
                    options.retry(ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE), RETRY_MIN_TEMPERATURE),
                    context.columns().size(), start);
            return second instanceof Outcome.Failed f
                    ? new Outcome.Failed(f.error() + " (also after a retry with another seed)", f.model(),
                    f.durationMs(), f.outputTokens())
                    : second;
        });
    }

    private Outcome attempt(String prompt, byte[] image, String mimeType, LlmCallOptions options, int expectedColumns,
                            long start) {
        try {
            Answer answer = llm.describeImageJson(SYSTEM_PROMPT, prompt, image, mimeType, SCHEMA, Answer.class, options);
            return tidy(answer.rows(), expectedColumns, llm.visionModel(), elapsedMs(start));
        } catch (LlmException.Rejected unusable) {
            Integer tokens = unusable instanceof LlmException.Truncated t ? t.outputTokens() : null;
            return new Outcome.Failed(unusable.getMessage(), llm.visionModel(), elapsedMs(start), tokens);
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
        String columns = c.columns().isEmpty() ? UNKNOWN_COLUMNS
                : KNOWN_COLUMNS.formatted(c.columns().size(), String.join(" | ", c.columns()), c.columns().size());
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