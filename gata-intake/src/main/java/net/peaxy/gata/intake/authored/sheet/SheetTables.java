package net.peaxy.gata.intake.authored.sheet;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Finds a sheet's table and checks its header (step 210). Pure, so every rule is tested on
 * hand-built grids.
 *
 * <p>Table data without a header is meaningless in a row chunk ("A-100 | 2 | 1.5" says nothing), so
 * a sheet must have one. The check can prove that a row is <i>not</i> a header; it cannot prove that
 * one is.
 *
 * <ol>
 * <li>Leading blank rows are skipped. Up to {@value #MAX_TITLE_ROWS} rows with a single filled cell
 *     above a wider row are <b>title rows</b> ("Pump P-101 Parts List – Rev C"); they become the
 *     table's caption, which every row chunk repeats.</li>
 * <li>The next row is the header. When it has gaps (a horizontal merge, or a blank cell right of a
 *     group heading) and the row under it is short labels that fill every gap, the two rows are one
 *     header, joined per column as "GROUP / NAME", so step 320 always gets exactly one header row.</li>
 * <li>The header is <b>rejected</b> when there is no data under it; when a column holds values but
 *     has no heading; when a heading is longer than {@value #MAX_HEADER_CELL} characters (data, or
 *     several headings run together); or when it <b>looks like data</b>: in the columns whose values
 *     are at least {@value #TYPED_PERCENT}% numbers or dates, at least half of the headings are
 *     numbers or dates as well. A known false rejection: a cross-tab whose headings are years stored
 *     as numbers over numeric data. The message names the cell, and storing the years as text fixes it.</li>
 * <li>A blank heading over a running number (0..n-1 or 1..n) is the index column of a pandas or
 *     database export. It carries no meaning, and row chunks number their rows, so it is dropped.</li>
 * <li>When no column holds numbers or dates there is nothing to compare, so the header is accepted
 *     and marked {@link Table#untyped()}.</li>
 * </ol>
 *
 * <p>A sheet whose cells are all in the first column and mostly longer than a label is a notes
 * sheet: its cells are paragraphs, not a table.
 */
public final class SheetTables {

    static final int MAX_TITLE_ROWS = 3;
    /** As TableNormalizer.MAX_HEADER_CELL: a longer cell is data or fused headings. */
    static final int MAX_HEADER_CELL = 120;
    /** Cells of a second header row are labels: at most this long. */
    static final int MAX_LABEL = 40;
    /** A column is typed when at least this share of its values are numbers or dates. */
    static final int TYPED_PERCENT = 80;
    /** Notes sheets: cells longer than this are sentences, not labels. */
    static final int SENTENCE_LENGTH = 60;

    /** What a sheet holds. */
    public sealed interface Outcome permits Table, Prose, Rejected {
    }

    /**
     * A table with one header row.
     *
     * @param titles      title rows above the header, for the caption
     * @param header      one name per column; a two-row header is joined as "GROUP / NAME"
     * @param rows        data rows, as wide as the header
     * @param headerRowNo spreadsheet row number of the header (its lower row for a two-row header)
     * @param untyped     no column holds numbers or dates, so the header could not be checked
     */
    public record Table(List<String> titles, List<String> header, List<List<String>> rows, int headerRowNo,
                        boolean untyped) implements Outcome {
        public Table {
            titles = List.copyOf(titles);
            header = List.copyOf(header);
            rows = rows.stream().map(List::copyOf).toList();
        }
    }

    /** A notes sheet: one column of sentences, kept as paragraphs. */
    public record Prose(List<String> paragraphs) implements Outcome {
        public Prose {
            paragraphs = List.copyOf(paragraphs);
        }
    }

    /** No table this sheet can give; {@code reason} names the row or cell. */
    public record Rejected(String reason) implements Outcome {
    }

    private SheetTables() {
    }

    public static Outcome read(SheetGrid grid) {
        List<List<SheetCell>> rows = grid.rows();
        int r = nextFilled(rows, 0);
        if (r < 0) {
            return new Rejected("the sheet is empty");
        }
        if (notes(rows)) {
            return new Prose(rows.stream().filter(row -> !row.isEmpty() && !row.getFirst().blank())
                    .map(row -> row.getFirst().text()).toList());
        }

        // Single-cell rows count as titles only when a wider row follows them; otherwise the sheet
        // is a one-column table and its first row is the header.
        List<String> titles = new ArrayList<>();
        List<Integer> singles = new ArrayList<>();
        int k = r;
        while (k >= 0 && singles.size() < MAX_TITLE_ROWS && filled(rows.get(k)) == 1) {
            singles.add(k);
            k = nextFilled(rows, k + 1);
        }
        if (!singles.isEmpty() && k >= 0 && filled(rows.get(k)) >= 2) {
            singles.forEach(i -> titles.add(rows.get(i).stream().filter(c -> !c.blank()).findFirst().orElseThrow().text()));
            r = k;
        }

        int width = width(rows, r);
        List<SheetCell> top = padded(rows.get(r), width);
        int below = nextFilled(rows, r + 1);
        List<SheetCell> labels = top;
        List<String> header;
        int headerRow = r;
        if (below >= 0 && groupOver(top, padded(rows.get(below), width))) {
            labels = padded(rows.get(below), width);
            header = joined(spanLeft(top), labels);
            headerRow = below;
        } else {
            header = top.stream().map(SheetCell::text).toList();
        }
        int headerRowNo = headerRow + 1;
        List<List<SheetCell>> data = rows.subList(headerRow + 1, rows.size()).stream()
                .filter(row -> filled(row) > 0)
                .map(row -> padded(row, width))
                .toList();
        if (data.isEmpty()) {
            return new Rejected("row %d has no data under it".formatted(headerRowNo));
        }

        boolean index = header.getFirst().isBlank() && runningNumber(data);
        int from = index ? 1 : 0;
        List<String> problems = new ArrayList<>();
        for (int c = from; c < width; c++) {
            int col = c;
            if (header.get(c).isBlank() && data.stream().anyMatch(row -> !row.get(col).blank())) {
                problems.add("column %s holds values but has no heading in row %d".formatted(letter(c), headerRowNo));
            } else if (header.get(c).length() > MAX_HEADER_CELL) {
                problems.add("%s%d is %d characters long, which is data, not a heading"
                        .formatted(letter(c), headerRowNo, header.get(c).length()));
            }
        }
        int typedColumns = 0;
        List<String> typedHeadings = new ArrayList<>();
        for (int c = from; c < width; c++) {
            int col = c;
            List<SheetCell> values = data.stream().map(row -> row.get(col)).filter(cell -> !cell.blank()).toList();
            long typed = values.stream().filter(SheetCell::typed).count();
            if (!values.isEmpty() && typed * 100 >= (long) TYPED_PERCENT * values.size()) {
                typedColumns++;
                if (labels.get(c).typed()) {
                    typedHeadings.add("%s%d (%s) is a %s like the values below it".formatted(letter(c), headerRowNo,
                            labels.get(c).text(), labels.get(c).kind().name().toLowerCase(Locale.ROOT)));
                }
            }
        }
        if (typedColumns > 0 && typedHeadings.size() * 2 >= typedColumns) {
            problems.add("row %d looks like data, not a header: %s".formatted(headerRowNo, String.join("; ", typedHeadings)));
        }
        if (!problems.isEmpty()) {
            return new Rejected(String.join("; ", problems));
        }

        List<List<String>> values = data.stream()
                .map(row -> row.subList(from, width).stream().map(SheetCell::text).toList())
                .toList();
        return new Table(titles, header.subList(from, width), values, headerRowNo, typedColumns == 0);
    }

    // ---------------------------------------------------------------- header rows

    /**
     * Whether {@code top} is a row of group headings over the labels in {@code below}: it has a gap
     * right of a filled cell (the cells a group heading spans), and {@code below} is short text
     * filling every gap of {@code top}.
     */
    static boolean groupOver(List<SheetCell> top, List<SheetCell> below) {
        boolean spans = false;
        for (int c = 1; c < top.size(); c++) {
            if (top.get(c).blank() && !top.get(c - 1).blank()) {
                spans = true;
                break;
            }
        }
        if (!spans) {
            return false;
        }
        for (int c = 0; c < top.size(); c++) {
            SheetCell b = below.get(c);
            if (b.typed() || b.text().length() > MAX_LABEL || (top.get(c).blank() && b.blank())) {
                return false;
            }
        }
        return true;
    }

    /** A group heading covers the blank cells to its right, as TableNormalizer reads a colspan. */
    private static List<SheetCell> spanLeft(List<SheetCell> row) {
        List<SheetCell> out = new ArrayList<>(row);
        for (int c = 1; c < out.size(); c++) {
            if (out.get(c).blank()) {
                out.set(c, out.get(c - 1));
            }
        }
        return out;
    }

    private static List<String> joined(List<SheetCell> groups, List<SheetCell> labels) {
        List<String> out = new ArrayList<>(labels.size());
        for (int c = 0; c < labels.size(); c++) {
            String g = groups.get(c).text();
            String l = labels.get(c).text();
            out.add(g.isBlank() || g.equals(l) ? l : l.isBlank() ? g : g + " / " + l);
        }
        return out;
    }

    // ---------------------------------------------------------------- helpers

    /** All cells in the first column, at least half of them sentences. */
    private static boolean notes(List<List<SheetCell>> rows) {
        if (!rows.stream().allMatch(row -> lastFilled(row) <= 0)) {
            return false;
        }
        List<SheetCell> cells = rows.stream().filter(row -> !row.isEmpty()).map(List::getFirst)
                .filter(c -> !c.blank()).toList();
        long sentences = cells.stream().filter(c -> c.text().length() > SENTENCE_LENGTH).count();
        return !cells.isEmpty() && sentences * 2 >= cells.size();
    }

    /** Columns from the first to the last filled one, over the rows from {@code from} on. */
    private static int width(List<List<SheetCell>> rows, int from) {
        return rows.subList(from, rows.size()).stream().mapToInt(row -> lastFilled(row) + 1).max().orElse(0);
    }

    private static boolean runningNumber(List<List<SheetCell>> data) {
        for (int i = 0; i < data.size(); i++) {
            String v = data.get(i).getFirst().text();
            if (!v.equals(String.valueOf(i)) && !v.equals(String.valueOf(i + 1))) {
                return false;
            }
        }
        return true;
    }

    private static int nextFilled(List<List<SheetCell>> rows, int from) {
        for (int r = from; r < rows.size(); r++) {
            if (filled(rows.get(r)) > 0) {
                return r;
            }
        }
        return -1;
    }

    private static long filled(List<SheetCell> row) {
        return row.stream().filter(c -> !c.blank()).count();
    }

    private static int lastFilled(List<SheetCell> row) {
        for (int c = row.size() - 1; c >= 0; c--) {
            if (!row.get(c).blank()) {
                return c;
            }
        }
        return -1;
    }

    private static List<SheetCell> padded(List<SheetCell> row, int width) {
        List<SheetCell> out = new ArrayList<>(row.subList(0, Math.min(row.size(), width)));
        while (out.size() < width) {
            out.add(SheetCell.BLANK);
        }
        return out;
    }

    /** Column letters as Excel shows them; a CSV opened in Excel shows the same. */
    static String letter(int c) {
        StringBuilder s = new StringBuilder();
        for (int n = c + 1; n > 0; n = (n - 1) / 26) {
            s.insert(0, (char) ('A' + (n - 1) % 26));
        }
        return s.toString();
    }
}
