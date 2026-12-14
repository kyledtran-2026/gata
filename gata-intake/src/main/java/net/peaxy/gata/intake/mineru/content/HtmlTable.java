package net.peaxy.gata.intake.mineru.content;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A MinerU table as a rectangular grid of cell texts.
 *
 * <p>MinerU writes a small, fixed subset of HTML: {@code <table>}, {@code <tr>}, {@code <td>} with
 * {@code rowspan}/{@code colspan} (quoted or not), {@code <img src>} inside cells, {@code <eq>} for
 * formulas, and the entities {@code &quot; &amp; &#x27; &lt; &gt;}. A tokenizer for that subset is
 * enough and avoids an HTML parser dependency; anything else between tags is kept as text.
 *
 * <p>Spans are expanded so every row has {@link #columnCount()} cells. A rowspan value is repeated
 * into each row it covers, because it describes each of them (one component name shared by several
 * part rows) and a row that lost it could not be read on its own once a large table is split.
 * A colspan is one wide cell, so the extra cells stay empty instead of printing the text again.
 */
public final class HtmlTable {

    private static final Pattern TAG = Pattern.compile("<(/?)([a-zA-Z][a-zA-Z0-9]*)([^>]*)>");
    private static final Pattern SPAN_ATTR = Pattern.compile("(rowspan|colspan)\\s*=\\s*[\"']?(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENTITY = Pattern.compile("&(#[xX]?[0-9a-fA-F]+|[a-zA-Z]+);");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    /** Guards against a corrupt span attribute allocating a huge grid. */
    private static final int MAX_SPAN = 500;

    private final List<List<String>> rows;
    private final int columnCount;

    private HtmlTable(List<List<String>> rows, int columnCount) {
        this.rows = rows;
        this.columnCount = columnCount;
    }

    public static HtmlTable empty() {
        return new HtmlTable(List.of(), 0);
    }

    /** A grid read some other way than from MinerU's HTML, such as by re-extraction; rows padded to the widest. */
    public static HtmlTable of(List<List<String>> rows) {
        int width = rows.stream().mapToInt(List::size).max().orElse(0);
        if (width == 0) {
            return empty();
        }
        List<List<String>> grid = rows.stream().map(r -> {
            List<String> out = new ArrayList<>(r);
            while (out.size() < width) {
                out.add("");
            }
            return List.copyOf(out);
        }).toList();
        return new HtmlTable(grid, width);
    }

    public static HtmlTable parse(String html) {
        if (html == null || html.isBlank()) {
            return empty();
        }
        List<List<RawCell>> rawRows = tokenize(html);
        return expand(rawRows);
    }

    public List<List<String>> rows() {
        return Collections.unmodifiableList(rows);
    }

    public int rowCount() {
        return rows.size();
    }

    public int columnCount() {
        return columnCount;
    }

    public boolean isEmpty() {
        return rows.isEmpty();
    }

    /**
     * This table followed by the rows of {@code next}, as when a table continues on the next page.
     * The first row of {@code next} is dropped when it repeats this table's first row (the header
     * printed again on every page). Rows are padded to the wider of the two column counts.
     */
    public HtmlTable append(HtmlTable next) {
        if (next.isEmpty()) {
            return this;
        }
        if (isEmpty()) {
            return next;
        }
        List<List<String>> combined = new ArrayList<>(rows);
        List<List<String>> extra = next.rows;
        if (normalized(extra.getFirst()).equals(normalized(rows.getFirst()))) {
            extra = extra.subList(1, extra.size());
        }
        combined.addAll(extra);
        int columns = Math.max(columnCount, next.columnCount);
        return new HtmlTable(pad(combined, columns), columns);
    }

    /** GitHub-flavored Markdown; the first row is the header row, as GFM requires one. */
    public String toMarkdown() {
        if (isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        appendMarkdownRow(out, rows.getFirst());
        out.append('|');
        out.append(" --- |".repeat(columnCount));
        out.append('\n');
        for (List<String> row : rows.subList(1, rows.size())) {
            appendMarkdownRow(out, row);
        }
        return out.toString();
    }

    private static void appendMarkdownRow(StringBuilder out, List<String> row) {
        out.append('|');
        for (String cell : row) {
            out.append(' ').append(cell.replace("|", "\\|")).append(" |");
        }
        out.append('\n');
    }

    // ---------------------------------------------------------------- parsing

    private record RawCell(String text, int rowspan, int colspan) {
    }

    private static List<List<RawCell>> tokenize(String html) {
        List<List<RawCell>> rows = new ArrayList<>();
        List<RawCell> row = null;
        StringBuilder cell = null;
        int rowspan = 1;
        int colspan = 1;
        int pos = 0;
        Matcher m = TAG.matcher(html);
        while (m.find()) {
            if (cell != null) {
                cell.append(html, pos, m.start());
            }
            pos = m.end();
            boolean closing = !m.group(1).isEmpty();
            String tag = m.group(2).toLowerCase();
            switch (tag) {
                case "tr" -> {
                    if (!closing) {
                        row = new ArrayList<>();
                        rows.add(row);
                    }
                }
                case "td", "th" -> {
                    if (!closing) {
                        if (row == null) { // a cell outside any <tr>: start a row for it
                            row = new ArrayList<>();
                            rows.add(row);
                        }
                        cell = new StringBuilder();
                        rowspan = 1;
                        colspan = 1;
                        Matcher a = SPAN_ATTR.matcher(m.group(3));
                        while (a.find()) {
                            int n = Math.clamp(Long.parseLong(a.group(2)), 1, MAX_SPAN);
                            if (a.group(1).equalsIgnoreCase("rowspan")) {
                                rowspan = n;
                            } else {
                                colspan = n;
                            }
                        }
                    } else if (cell != null) {
                        row.add(new RawCell(cellText(cell), rowspan, colspan));
                        cell = null;
                    }
                }
                case "img" -> {
                    if (cell != null) {
                        cell.append(" [image] ");
                    }
                }
                case "eq" -> {
                    if (cell != null) {
                        cell.append(closing ? "$ " : " $");
                    }
                }
                case "br" -> {
                    if (cell != null) {
                        cell.append(' ');
                    }
                }
                default -> {
                    // table, tbody, thead, and unknown tags carry no text of their own
                }
            }
        }
        if (cell != null && row != null) { // unterminated last cell
            cell.append(html, pos, html.length());
            row.add(new RawCell(cellText(cell), rowspan, colspan));
        }
        rows.removeIf(List::isEmpty);
        return rows;
    }

    private static String cellText(StringBuilder raw) {
        return SPACES.matcher(decodeEntities(raw.toString())).replaceAll(" ").strip();
    }

    static String decodeEntities(String s) {
        if (s.indexOf('&') < 0) {
            return s;
        }
        Matcher m = ENTITY.matcher(s);
        StringBuilder out = new StringBuilder(s.length());
        while (m.find()) {
            String e = m.group(1);
            String replacement = switch (e) {
                case "quot" -> "\"";
                case "amp" -> "&";
                case "lt" -> "<";
                case "gt" -> ">";
                case "apos" -> "'";
                case "nbsp" -> " ";
                default -> {
                    if (e.startsWith("#")) {
                        try {
                            boolean hex = e.length() > 1 && (e.charAt(1) == 'x' || e.charAt(1) == 'X');
                            int cp = Integer.parseInt(e.substring(hex ? 2 : 1), hex ? 16 : 10);
                            yield Character.isValidCodePoint(cp) ? Character.toString(cp) : m.group();
                        } catch (NumberFormatException ex) {
                            yield m.group();
                        }
                    }
                    yield m.group();
                }
            };
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Places cells on a grid, honoring spans, so every row ends up with the same number of columns. */
    private static HtmlTable expand(List<List<RawCell>> rawRows) {
        List<List<String>> grid = new ArrayList<>();
        for (int r = 0; r < rawRows.size(); r++) {
            List<String> gridRow = rowAt(grid, r);
            int c = 0;
            for (RawCell cell : rawRows.get(r)) {
                while (c < gridRow.size() && gridRow.get(c) != null) {
                    c++; // occupied by a rowspan from above
                }
                for (int dr = 0; dr < cell.rowspan(); dr++) {
                    // Rows a rowspan reaches beyond the last <tr> are not created.
                    if (r + dr >= rawRows.size()) {
                        break;
                    }
                    List<String> target = rowAt(grid, r + dr);
                    for (int dc = 0; dc < cell.colspan(); dc++) {
                        set(target, c + dc, dc == 0 ? cell.text() : "");
                    }
                }
                c += cell.colspan();
            }
        }
        int columns = grid.stream().mapToInt(List::size).max().orElse(0);
        return new HtmlTable(pad(grid, columns), columns);
    }

    private static List<String> rowAt(List<List<String>> grid, int r) {
        while (grid.size() <= r) {
            grid.add(new ArrayList<>());
        }
        return grid.get(r);
    }

    private static void set(List<String> row, int c, String value) {
        while (row.size() <= c) {
            row.add(null);
        }
        if (row.get(c) == null) {
            row.set(c, value);
        }
    }

    private static List<List<String>> pad(List<List<String>> grid, int columns) {
        List<List<String>> out = new ArrayList<>(grid.size());
        for (List<String> row : grid) {
            List<String> padded = new ArrayList<>(columns);
            for (int c = 0; c < columns; c++) {
                String v = c < row.size() ? row.get(c) : null;
                padded.add(v == null ? "" : v);
            }
            out.add(List.copyOf(padded));
        }
        return out;
    }

    private static List<String> normalized(List<String> row) {
        return row.stream().map(s -> s.toLowerCase().replaceAll("\\W+", "")).toList();
    }
}
