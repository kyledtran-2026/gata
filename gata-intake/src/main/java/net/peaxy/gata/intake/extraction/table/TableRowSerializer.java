package net.peaxy.gata.intake.extraction.table;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Turns a stored table into chunk texts for retrieval: one chunk with the table's description and
 * row chunks that each stand on their own.
 *
 * <p>A row chunk found by search must answer a question without its neighbours, so every row chunk
 * starts with the table's name, section, and row range, and every row is written as
 * {@code COLUMN: value} pairs ("PART NUMBER: 7A20520 | DESCRIPTION: PLATFORM MN PNL | QTY PER ASSY:
 * 11"), not as a bare grid whose meaning sits in a header the chunk does not contain. Empty cells
 * are left out. Rows are never split; a chunk ends before the row that would take it past
 * {@code maxChars}, and a row longer than that is a chunk of its own. Headings printed over the
 * columns ("Load (pounds)" over "24,000 / XX") go with the location, because without them the
 * column names do not say what the values are.
 *
 * <p>Pure: step 400 reads the table from gata_tables and gata_table_rows and passes it here.
 */
public final class TableRowSerializer {

    private TableRowSerializer() {
    }

    /**
     * A table as stored.
     *
     * @param name        label and caption ("Table 7-83 Platform Main Panel Parts Breakdown"), or a
     *                    fallback such as "Table on page 2-333" for an uncaptioned table
     * @param pages       printed page labels of the parts; blank labels are dropped, so a table of a
     *                    document without pages (an authored file) has none and no "Page:" line
     * @param titles      headings printed over the columns ("Load (pounds)"), which give the column
     *                    names their meaning
     * @param columns     column names, one per column
     * @param description the stored description, or null when the table was not described
     */
    public record Input(String name, @Nullable String sectionPath, List<String> pages, List<String> titles,
                        List<String> columns, List<NormalizedTable.Row> rows, @Nullable TableDescription description) {

        public Input {
            pages = pages.stream().filter(p -> !p.isBlank()).toList(); // an authored table has no pages
            titles = List.copyOf(titles);
            columns = List.copyOf(columns);
            rows = List.copyOf(rows);
        }

        /** A table without headings over its columns. */
        public Input(String name, @Nullable String sectionPath, List<String> pages, List<String> columns,
                     List<NormalizedTable.Row> rows, @Nullable TableDescription description) {
            this(name, sectionPath, pages, List.of(), columns, rows, description);
        }
    }

    /**
     * One chunk.
     *
     * @param firstRow first row number in the chunk; 0 for the description chunk
     * @param lastRow  last row number in the chunk; 0 for the description chunk
     * @param pageIdxs pages of the rows in the chunk, where known; empty for the description chunk
     */
    public record Chunk(Kind kind, String text, int firstRow, int lastRow, List<Integer> pageIdxs) {

        public enum Kind { DESCRIPTION, ROWS }
    }

    public static List<Chunk> serialize(Input table, int maxChars) {
        List<Chunk> chunks = new ArrayList<>();
        if (table.description() != null) {
            chunks.add(new Chunk(Chunk.Kind.DESCRIPTION, descriptionText(table), 0, 0, List.of()));
        }
        int total = table.rows().size();
        List<NormalizedTable.Row> current = new ArrayList<>();
        int length = 0;
        for (NormalizedTable.Row row : table.rows()) {
            String line = rowText(table.columns(), row);
            int header = header(table, row.rowNo(), row.rowNo(), total).length();
            if (!current.isEmpty() && header + length + line.length() + 1 > maxChars) {
                chunks.add(rowChunk(table, current, total));
                current.clear();
                length = 0;
            }
            current.add(row);
            length += line.length() + 1;
        }
        if (!current.isEmpty()) {
            chunks.add(rowChunk(table, current, total));
        }
        return chunks;
    }

    static String descriptionText(Input t) {
        TableDescription d = Objects.requireNonNull(t.description());
        StringBuilder out = new StringBuilder(t.name()).append('\n');
        location(t, out);
        if (!d.title().isEmpty()) {
            out.append(d.title()).append(".\n");
        }
        out.append(d.purpose()).append(' ').append(d.summary()).append('\n');
        if (!d.columns().isEmpty()) {
            out.append("Columns: ").append(d.columns().stream()
                    .map(c -> c.column() + " (" + c.meaning() + ")")
                    .collect(Collectors.joining("; "))).append('\n');
        } else if (!t.columns().isEmpty()) {
            out.append("Columns: ").append(String.join("; ", t.columns())).append('\n');
        }
        out.append("Rows: ").append(t.rows().size());
        return out.toString().strip();
    }

    /** {@code COLUMN: value} pairs; a cell beyond the named columns (a wider page) is named by position. */
    static String rowText(List<String> columns, NormalizedTable.Row row) {
        List<String> pairs = new ArrayList<>();
        for (int c = 0; c < row.cells().size(); c++) {
            String value = row.cells().get(c).replace('\n', ' ').strip();
            if (value.isEmpty()) {
                continue;
            }
            String name = c < columns.size() && !columns.get(c).isBlank() ? columns.get(c) : "Column " + (c + 1);
            pairs.add(name + ": " + value);
        }
        return String.join(" | ", pairs);
    }

    private static Chunk rowChunk(Input t, List<NormalizedTable.Row> rows, int total) {
        int first = rows.getFirst().rowNo();
        int last = rows.getLast().rowNo();
        StringBuilder text = new StringBuilder(header(t, first, last, total));
        rows.forEach(r -> text.append(rowText(t.columns(), r)).append('\n'));
        List<Integer> pages = new ArrayList<>(rows.stream()
                .map(NormalizedTable.Row::pageIdx)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(TreeSet::new)));
        return new Chunk(Chunk.Kind.ROWS, text.toString().strip(), first, last, pages);
    }

    private static String header(Input t, int first, int last, int total) {
        StringBuilder out = new StringBuilder(t.name());
        out.append(first == last ? " (row %d of %d)".formatted(first, total)
                : " (rows %d-%d of %d)".formatted(first, last, total)).append('\n');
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
