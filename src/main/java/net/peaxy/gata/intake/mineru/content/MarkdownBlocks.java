package net.peaxy.gata.intake.mineru.content;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Block-level Markdown from MinerU 4's {@code structured_content.json}: list items, tables, and
 * code. Pure, so every rule is unit tested.
 */
public final class MarkdownBlocks {

    /** A list item line: indent, a bullet or a number with {@code .} or {@code )}, then the text. */
    private static final Pattern ITEM = Pattern.compile("^(\\s*)([-*+]|\\d{1,9}[.)])\\s+(.*)$");
    private static final Pattern DELIMITER_CELL = Pattern.compile(":?-{3,}:?");
    private static final Pattern IMAGE = Pattern.compile("^!\\[[^\\]]*]\\([^)]*\\)$");
    private static final Pattern BREAK = Pattern.compile("(?i)<br\\s*/?>");

    private MarkdownBlocks() {
    }

    /**
     * The items of a Markdown list, nested ones flattened in order. Each item keeps its marker,
     * as MinerU's {@code content_list_v2.json} items do: "1. Shut down the APU." for a numbered
     * item, "- Gear pump" for a bullet ({@code *} and {@code +} bullets are written as {@code -}).
     * A line without a marker continues the item above.
     */
    public static List<RichText> listItems(String markdown) {
        List<StringBuilder> items = new ArrayList<>();
        for (String line : lines(markdown)) {
            if (line.isBlank()) {
                continue;
            }
            Matcher m = ITEM.matcher(line);
            if (m.matches()) {
                String marker = m.group(2);
                boolean numbered = Character.isDigit(marker.charAt(0));
                // The marker is escaped so InlineMarkdown keeps it as text, not as emphasis.
                items.add(new StringBuilder((numbered ? marker.replace(')', '.') : "\\-") + " " + m.group(3)));
            } else if (items.isEmpty()) {
                items.add(new StringBuilder(line.strip()));
            } else {
                items.getLast().append(' ').append(line.strip());
            }
        }
        return items.stream().map(b -> InlineMarkdown.parse(b.toString())).filter(t -> !t.isBlank()).toList();
    }

    /** Index and table-of-contents entries: one per line, list markers removed. */
    public static List<RichText> lineEntries(String markdown) {
        List<RichText> entries = new ArrayList<>();
        for (String line : lines(markdown)) {
            Matcher m = ITEM.matcher(line);
            RichText entry = InlineMarkdown.parse(m.matches() ? m.group(3) : line.strip());
            if (!entry.isBlank()) {
                entries.add(entry);
            }
        }
        return entries;
    }

    /**
     * A table's body as the HTML GATA's table code reads. MinerU writes a table that Markdown can
     * hold as a pipe table, and one with merged cells as HTML, which is passed through. An image
     * reference (a table MinerU kept only as a picture) or nothing gives "", the same as a table
     * without HTML in {@code content_list_v2.json}.
     */
    public static String tableHtml(@Nullable String content) {
        String body = content == null ? "" : content.strip();
        if (body.isEmpty() || IMAGE.matcher(body).matches()) {
            return "";
        }
        if (body.regionMatches(true, 0, "<table", 0, 6)) {
            return body;
        }
        List<List<String>> rows = new ArrayList<>();
        for (String line : lines(body)) {
            String row = line.strip();
            if (!row.startsWith("|")) {
                continue;
            }
            List<String> cells = cells(row);
            if (!cells.isEmpty() && cells.stream().allMatch(c -> DELIMITER_CELL.matcher(c).matches())) {
                continue; // the | --- | --- | line under the header
            }
            rows.add(cells);
        }
        if (rows.isEmpty()) {
            return "";
        }
        // The first row is the Markdown header, written as <th> cells as MinerU writes a native
        // table's header row in content_list_v2.json; GATA's table code reads both cell kinds.
        StringBuilder html = new StringBuilder("<table>");
        for (int r = 0; r < rows.size(); r++) {
            String cellTag = r == 0 ? "th" : "td";
            html.append("<tr>");
            for (String cell : rows.get(r)) {
                html.append('<').append(cellTag).append('>').append(cellHtml(cell)).append("</").append(cellTag).append('>');
            }
            html.append("</tr>");
        }
        return html.append("</table>").toString();
    }

    /** Whether a table's HTML has merged cells, as MinerU's {@code table_type} said. */
    public static String tableType(String html) {
        String lower = html.toLowerCase(Locale.ROOT);
        return lower.contains("rowspan") || lower.contains("colspan") ? "complex_table" : "simple_table";
    }

    /** The code inside a fenced block ({@code ```lang ... ```}), or the text as it is when unfenced. */
    public static String codeBody(@Nullable String markdown) {
        List<String> lines = new ArrayList<>(lines(markdown == null ? "" : markdown.strip()));
        if (lines.size() >= 2 && lines.getFirst().startsWith("```") && lines.getLast().startsWith("```")) {
            return String.join("\n", lines.subList(1, lines.size() - 1));
        }
        return String.join("\n", lines);
    }

    /** The language of a fenced block ({@code ```python}), or null. */
    public static @Nullable String codeLanguage(@Nullable String markdown) {
        String first = lines(markdown == null ? "" : markdown.strip()).getFirst();
        String lang = first.startsWith("```") ? first.substring(3).strip() : "";
        return lang.isEmpty() ? null : lang;
    }

    /** A display formula without its {@code $$} or {@code \[ \]} delimiters. */
    public static String displayMath(@Nullable String content) {
        String math = content == null ? "" : content.strip();
        if (math.startsWith("$$") && math.endsWith("$$") && math.length() >= 4) {
            return math.substring(2, math.length() - 2).strip();
        }
        if (math.startsWith("\\[") && math.endsWith("\\]") && math.length() >= 4) {
            return math.substring(2, math.length() - 2).strip();
        }
        return math;
    }

    /**
     * Cells of a pipe-table row. In a cell MinerU escapes only the pipe, so {@code \|} is a literal
     * pipe and every other character, {@code *} and {@code _} included, is literal.
     */
    static List<String> cells(String row) {
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        int start = row.startsWith("|") ? 1 : 0;
        for (int k = start; k < row.length(); k++) {
            char c = row.charAt(k);
            if (c == '\\' && k + 1 < row.length() && row.charAt(k + 1) == '|') {
                cell.append('|');
                k++;
            } else if (c == '|') {
                cells.add(cell.toString().strip());
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        if (!cell.toString().isBlank()) {
            cells.add(cell.toString().strip()); // a row without a closing pipe
        }
        return cells;
    }

    /** A cell's text as HTML: escaped, with Markdown line breaks ({@code <br>}) kept as breaks. */
    private static String cellHtml(String cell) {
        String[] parts = BREAK.split(cell, -1);
        StringBuilder out = new StringBuilder();
        for (int k = 0; k < parts.length; k++) {
            if (k > 0) {
                out.append("<br>");
            }
            out.append(escape(parts[k].strip()));
        }
        return out.toString();
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static List<String> lines(@Nullable String s) {
        List<String> lines = s == null ? List.of() : s.lines().toList();
        return lines.isEmpty() ? List.of("") : lines;
    }
}
