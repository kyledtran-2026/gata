package net.peaxy.gata.intake.authored.sheet;

import net.peaxy.gata.intake.authored.ContentListJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Sheets to content-list blocks for step 210: per sheet, a heading when it has a real name, then its
 * table or its paragraphs. Pure.
 *
 * <ul>
 * <li>A sheet named other than "Sheet1" gets a level-1 heading with its name, so its rows are found
 *     under it. A CSV has no sheet name and gets none.</li>
 * <li>A table's caption is its title rows, else the sheet's name, else the file name: every row
 *     chunk starts with it, so a row found alone still says what it is from.</li>
 * <li>The table goes out as HTML with the header as its first row, the form step 320 reads, which
 *     takes exactly that one row as the header of an authored table.</li>
 * <li>A rejected sheet is left out and reported in {@link Result#skipped()}; the step fails only
 *     when no sheet gives anything.</li>
 * </ul>
 */
public final class SheetContentList {

    private static final Pattern DEFAULT_NAME = Pattern.compile("(?i)sheet\\s*\\d+");

    /**
     * @param skipped sheet name ("CSV" for a CSV) to the reason its table was rejected
     * @param untyped sheets whose header was accepted without a check, because no column held numbers or dates
     * @param tables  sheets that gave a table
     */
    public record Result(List<Map<String, Object>> blocks, Map<String, String> skipped, List<String> untyped,
                         int tables) {
        public Result {
            blocks = List.copyOf(blocks);
            skipped = Map.copyOf(skipped);
            untyped = List.copyOf(untyped);
        }
    }

    private SheetContentList() {
    }

    /** @param fileCaption the file name without its extension, the caption of last resort */
    public static Result blocks(List<SheetGrid> sheets, String fileCaption) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, String> skipped = new LinkedHashMap<>();
        List<String> untyped = new ArrayList<>();
        int tables = 0;
        for (SheetGrid sheet : sheets) {
            String name = sheet.name() == null ? "CSV" : sheet.name();
            boolean named = sheet.name() != null && !sheet.name().isBlank() && !DEFAULT_NAME.matcher(sheet.name().strip()).matches();
            switch (SheetTables.read(sheet)) {
                case SheetTables.Rejected r -> skipped.put(name, r.reason());
                case SheetTables.Prose p -> {
                    if (named) {
                        out.add(ContentListJson.title(sheet.name().strip(), 1));
                    }
                    p.paragraphs().forEach(text -> out.add(ContentListJson.paragraph(text)));
                }
                case SheetTables.Table t -> {
                    if (named) {
                        out.add(ContentListJson.title(sheet.name().strip(), 1));
                    }
                    if (t.untyped()) {
                        untyped.add(name);
                    }
                    String caption = !t.titles().isEmpty() ? String.join(" – ", t.titles())
                            : named ? sheet.name().strip() : fileCaption;
                    out.add(ContentListJson.table(caption, html(t.header(), t.rows())));
                    tables++;
                }
            }
        }
        return new Result(out, skipped, untyped, tables);
    }

    /** Plain td cells: by the authored-table contract the first row is the header, so no th is needed. */
    static String html(List<String> header, List<List<String>> rows) {
        StringBuilder out = new StringBuilder("<table>");
        row(out, header);
        rows.forEach(r -> row(out, r));
        return out.append("</table>").toString();
    }

    private static void row(StringBuilder out, List<String> cells) {
        out.append("<tr>");
        cells.forEach(c -> out.append("<td>").append(escape(c)).append("</td>"));
        out.append("</tr>");
    }

    /** HtmlTable decodes these entities back; a cell's own "<b>" or "&" is text, not markup. */
    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
