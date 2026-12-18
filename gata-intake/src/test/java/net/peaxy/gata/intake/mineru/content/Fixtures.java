package net.peaxy.gata.intake.mineru.content;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds content-list input in the shape Jackson produces for {@code content_list_v2.json}, so tests
 * state blocks in a line each instead of in JSON text.
 */
public final class Fixtures {

    private Fixtures() {
    }

    public static ContentList contentList(List<?>... pages) {
        return ContentListReader.fromTree(Arrays.asList(pages));
    }

    /** A content list as step 210 writes it: authored, every block on page 0. */
    public static ContentList authoredContentList(List<?>... pages) {
        return ContentListReader.fromTree(Arrays.asList(pages), ContentList.Origin.AUTHORED);
    }

    /** One page; arguments are block maps from the methods below. */
    public static List<Object> page(Object... blocks) {
        return List.of(blocks);
    }

    public static Map<String, Object> paragraph(String text, int x0, int y0) {
        return block("paragraph", Map.of("paragraph_content", spans(text)), x0, y0, 900, y0 + 20);
    }

    public static Map<String, Object> paragraph(String text) {
        return paragraph(text, 100, 100);
    }

    public static Map<String, Object> title(String text, int x0, int y0) {
        return block("title", Map.of("title_content", spans(text), "level", 2), x0, y0, x0 + 200, y0 + 20);
    }

    public static Map<String, Object> title(String text) {
        return title(text, 400, 100);
    }

    /** A heading as step 210 writes it: the author's level, no box. */
    public static Map<String, Object> heading(String text, int level) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("type", "title");
        b.put("content", Map.of("title_content", spans(text), "level", level));
        return b;
    }

    /** A paragraph as step 210 writes it: no box. */
    public static Map<String, Object> text(String text) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("type", "paragraph");
        b.put("content", Map.of("paragraph_content", spans(text)));
        return b;
    }

    public static Map<String, Object> pageNumber(String text) {
        return block("page_number", Map.of("page_number_content", spans(text)), 900, 945, 940, 957);
    }

    public static Map<String, Object> header(String text) {
        return block("page_header", Map.of("page_header_content", spans(text)), 770, 40, 940, 56);
    }

    public static Map<String, Object> footer(String text) {
        return block("page_footer", Map.of("page_footer_content", spans(text)), 100, 900, 600, 920);
    }

    public static Map<String, Object> footnote(String text) {
        return block("page_footnote", Map.of("page_footnote_content", spans(text)), 110, 830, 940, 880);
    }

    public static Map<String, Object> table(String caption, String html, int y0, int y1) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("image_source", Map.of("path", "images/t" + y0 + ".jpg"));
        c.put("table_caption", caption.isEmpty() ? List.of() : spans(caption));
        c.put("table_footnote", List.of());
        c.put("html", html);
        c.put("table_type", "simple_table");
        c.put("table_nest_level", 1);
        return block("table", c, 100, y0, 900, y1);
    }

    public static Map<String, Object> image(String caption, int x0, int y0, int x1, int y1) {
        return block("image", Map.of("image_source", Map.of("path", "images/i" + y0 + ".jpg"),
                "image_caption", caption.isEmpty() ? List.of() : spans(caption), "image_footnote", List.of()), x0, y0, x1, y1);
    }

    public static Map<String, Object> block(String type, Map<String, Object> content, int x0, int y0, int x1, int y1) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("type", type);
        b.put("content", content);
        b.put("bbox", List.of(x0, y0, x1, y1));
        return b;
    }

    public static List<Map<String, Object>> spans(String text) {
        return List.of(Map.of("type", "text", "content", text));
    }

    /** "<table><tr><td>a</td>...</tr>...</table>" from rows of cells. */
    public static String html(String[]... rows) {
        StringBuilder out = new StringBuilder("<table>");
        for (String[] row : rows) {
            out.append("<tr>");
            for (String cell : row) {
                out.append("<td rowspan=1 colspan=1>").append(cell).append("</td>");
            }
            out.append("</tr>");
        }
        return out.append("</table>").toString();
    }
}
