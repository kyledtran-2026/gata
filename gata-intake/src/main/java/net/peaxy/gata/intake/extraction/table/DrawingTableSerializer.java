package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.table.TableRowSerializer.Chunk;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Turns a stored DRAWING table into chunk texts: one chunk that puts the table with its figure,
 * then the table's content.
 *
 * <p>A drawing table means little on its own. A legend ("FDCS: Flight Deck Control Station") or a
 * key to callouts ("Position No. 3: SCAN STATE indicator") answers questions only next to the
 * drawing it explains, so the first chunk holds the table's name and location, the figure's title,
 * description, and callouts from step 300 when the table is linked to one, and the column names. No
 * model writes a description for a drawing table; the figure's description is the one it has.
 *
 * <p>The content follows in one of two forms:
 *
 * <ul>
 * <li><b>Rows</b>, as {@link TableRowSerializer} writes them, for a legend, a callout key, a fault
 *     or command history: each row says something of its own.</li>
 * <li><b>Distinct values per column</b> for a screen read as a grid, where most cells repeat
 *     ("EXTENDED", "EXTENDING" under twenty actuators): fewer than {@value #DISTINCT_SHARE_PERCENT}%
 *     of the filled cells are different, over at least {@value #MIN_CELLS_FOR_VALUES} filled cells.
 *     Twenty near-identical row chunks would crowd search results; one chunk with each column's
 *     values keeps every actuator tag and state findable.</li>
 * </ul>
 *
 * <p>A table whose header MinerU fused into one cell ({@link NormalizedTable#headerCollapsed()})
 * gets the first chunk only, saying the grid is unreadable: its cells cannot be matched to columns,
 * and re-extraction will replace them.
 *
 * <p>Pure: step 400 reads the table from gata_tables and gata_table_rows, and the figure from
 * gata_images, and passes them here.
 */
public final class DrawingTableSerializer {

    /** A screen grid has fewer distinct filled cells than this share of all filled cells. */
    static final int DISTINCT_SHARE_PERCENT = 40;
    /** Below this many filled cells a table is too small for the share to say anything. */
    static final int MIN_CELLS_FOR_VALUES = 30;

    private DrawingTableSerializer() {
    }

    /**
     * The figure a drawing table belongs to, as step 300 described it.
     *
     * @param labels callouts, such as "3: SCAN STATE indicator"
     */
    public record Figure(String title, String description, List<String> labels) {
        public Figure {
            labels = List.copyOf(labels);
        }
    }

    /**
     * A drawing table as stored.
     *
     * @param name            label and caption ("Figure 2-45 Typical HMI Touchscreen ..."), or a fallback
     *                        such as "Drawing table on page 2-325"
     * @param titles          headings printed over the columns
     * @param headerCollapsed MinerU fused the header into one cell, so the rows are not usable
     * @param figure          the linked figure's description; null when the table has no figure or
     *                        step 300 did not describe it
     */
    public record Input(String name, @Nullable String sectionPath, List<String> pages, List<String> titles,
                        List<String> columns, List<NormalizedTable.Row> rows, boolean headerCollapsed,
                        @Nullable Figure figure) {

        public Input {
            pages = List.copyOf(pages);
            titles = List.copyOf(titles);
            columns = List.copyOf(columns);
            rows = List.copyOf(rows);
        }
    }

    public static List<Chunk> serialize(Input t, int maxChars) {
        List<Chunk> chunks = new ArrayList<>();
        chunks.add(new Chunk(Chunk.Kind.DESCRIPTION, headText(t), 0, 0, List.of()));
        if (t.headerCollapsed() || t.rows().isEmpty()) {
            return chunks;
        }
        if (screenGrid(t.rows())) {
            chunks.addAll(valueChunks(t, maxChars));
        } else {
            chunks.addAll(TableRowSerializer.serialize(new TableRowSerializer.Input(t.name(), t.sectionPath(),
                    t.pages(), t.titles(), t.columns(), t.rows(), null), maxChars));
        }
        return chunks;
    }

    static String headText(Input t) {
        StringBuilder out = new StringBuilder(t.name()).append('\n');
        location(t, out);
        Figure f = t.figure();
        if (f != null) {
            String title = f.title().isBlank() ? "" : f.title().strip() + ". ";
            out.append("Figure: ").append(title).append(f.description().strip()).append('\n');
            if (!f.labels().isEmpty()) {
                out.append("Callouts: ").append(String.join("; ", f.labels())).append('\n');
            }
        }
        if (!t.columns().isEmpty() && !t.headerCollapsed()) {
            out.append("Columns: ").append(String.join("; ", t.columns())).append('\n');
        }
        if (t.headerCollapsed()) {
            out.append("Rows: not readable; the table's header was printed into one cell and the page needs re-extraction");
        } else {
            out.append("Rows: ").append(t.rows().size());
        }
        return out.toString().strip();
    }

    /** Whether most filled cells repeat, as on a status screen read as a grid. */
    static boolean screenGrid(List<NormalizedTable.Row> rows) {
        List<String> filled = rows.stream()
                .flatMap(r -> r.cells().stream())
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .toList();
        if (filled.size() < MIN_CELLS_FOR_VALUES) {
            return false;
        }
        long distinct = filled.stream().distinct().count();
        return distinct * 100 < (long) filled.size() * DISTINCT_SHARE_PERCENT;
    }

    /**
     * {@code COLUMN: value; value; ...} lines with each column's distinct values in the order they
     * first appear, split over chunks between lines when longer than {@code maxChars}.
     */
    static List<Chunk> valueChunks(Input t, int maxChars) {
        int width = t.rows().stream().mapToInt(r -> r.cells().size()).max().orElse(0);
        List<String> lines = new ArrayList<>();
        for (int c = 0; c < width; c++) {
            Set<String> values = new LinkedHashSet<>();
            for (NormalizedTable.Row r : t.rows()) {
                if (c < r.cells().size()) {
                    String v = r.cells().get(c).replace('\n', ' ').strip();
                    if (!v.isEmpty()) {
                        values.add(v);
                    }
                }
            }
            if (!values.isEmpty()) {
                String name = c < t.columns().size() && !t.columns().get(c).isBlank() ? t.columns().get(c) : "Column " + (c + 1);
                lines.add(name + ": " + String.join("; ", values));
            }
        }
        String header = valuesHeader(t);
        List<Integer> pages = t.rows().stream().map(NormalizedTable.Row::pageIdx)
                .filter(p -> p != null).distinct().sorted().toList();
        int last = t.rows().getLast().rowNo();
        int first = t.rows().getFirst().rowNo();
        List<Chunk> out = new ArrayList<>();
        StringBuilder text = new StringBuilder(header);
        for (String line : lines) {
            if (text.length() > header.length() && text.length() + line.length() + 1 > maxChars) {
                out.add(new Chunk(Chunk.Kind.ROWS, text.toString().strip(), first, last, pages));
                text = new StringBuilder(header);
            }
            text.append(line).append('\n');
        }
        out.add(new Chunk(Chunk.Kind.ROWS, text.toString().strip(), first, last, pages));
        return out;
    }

    private static String valuesHeader(Input t) {
        StringBuilder out = new StringBuilder(t.name())
                .append(" (values shown in ").append(t.rows().size()).append(" rows)\n");
        location(t, out);
        return out.toString();
    }

    private static void location(Input t, StringBuilder out) {
        if (t.sectionPath() != null && !t.sectionPath().isBlank()) {
            out.append("Section: ").append(t.sectionPath().strip()).append('\n');
        }
        if (!t.pages().isEmpty()) {
            out.append(t.pages().size() == 1 ? "Page: " + t.pages().getFirst()
                    : "Pages: " + t.pages().getFirst() + " to " + t.pages().getLast()).append('\n');
        }
        if (!t.titles().isEmpty()) {
            out.append("Headings: ").append(String.join("; ", t.titles())).append('\n');
        }
    }
}
