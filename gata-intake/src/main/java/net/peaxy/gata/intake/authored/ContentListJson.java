package net.peaxy.gata.intake.authored;

import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Blocks in MinerU's {@code content_list_v2.json} shape, as the maps and lists that
 * {@link net.peaxy.gata.intake.mineru.content.ContentListReader} walks. Step 210's converters build a
 * document with these, and the step writes them as one page of JSON.
 *
 * <p>No {@code bbox} is written. A block without one reads as {@code BBox.NONE}, which the layout
 * rules (indents, top of page, figure size) leave alone, as they should for a file without a layout.
 * Element indexes are not written either: the reader assigns them in file order.
 */
public final class ContentListJson {

    private ContentListJson() {
    }

    /** A heading; {@code level} is the author's (1 for {@code #}), which authored structure uses as the depth. */
    public static Map<String, Object> title(String text, int level) {
        return block("title", Map.of("title_content", spans(text), "level", level));
    }

    public static Map<String, Object> paragraph(String text) {
        return block("paragraph", Map.of("paragraph_content", spans(text)));
    }

    /** A bulleted or numbered list, one entry per item. */
    public static Map<String, Object> list(List<String> items) {
        List<Map<String, Object>> listItems = items.stream()
                .map(item -> Map.<String, Object>of("item_content", spans(item)))
                .toList();
        return block("list", Map.of("list_type", "text_list", "list_items", listItems));
    }

    /** Preformatted text: a code block, or column-aligned text whose spacing carries meaning. */
    public static Map<String, Object> code(@Nullable String language, String body) {
        Map<String, Object> content = new LinkedHashMap<>(); // Map.of refuses the null language
        content.put("code_language", language);
        content.put("code_content", spans(body));
        return block("code", content);
    }

    /** A table as HTML, the form StructureBuilder parses MinerU's tables from; an empty caption is left out. */
    public static Map<String, Object> table(String caption, String html) {
        return block("table", Map.of(
                "table_caption", caption.isBlank() ? List.of() : spans(caption.strip()),
                "html", html));
    }

    private static Map<String, Object> block(String type, Map<String, Object> content) {
        return Map.of("type", type, "content", content);
    }

    private static List<Map<String, String>> spans(String text) {
        return List.of(Map.of("type", "text", "content", text));
    }
}
