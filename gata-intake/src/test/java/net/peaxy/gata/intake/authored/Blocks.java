package net.peaxy.gata.intake.authored;

import java.util.List;
import java.util.Map;

/** Reads the block maps step 210's converters produce, so tests state what they expect in a line. */
public final class Blocks {

    private Blocks() {
    }

    public static String type(Map<String, Object> block) {
        return (String) block.get("type");
    }

    public static List<String> types(List<Map<String, Object>> blocks) {
        return blocks.stream().map(Blocks::type).toList();
    }

    /** The text of a title, paragraph, or code block. */
    public static String text(Map<String, Object> block) {
        String field = switch (type(block)) {
            case "title" -> "title_content";
            case "paragraph" -> "paragraph_content";
            case "code" -> "code_content";
            default -> throw new IllegalArgumentException("No text field in a " + type(block));
        };
        return spanText(content(block).get(field));
    }

    public static int level(Map<String, Object> block) {
        return (Integer) content(block).get("level");
    }

    public static List<String> items(Map<String, Object> block) {
        return ((List<?>) content(block).get("list_items")).stream()
                .map(item -> spanText(((Map<?, ?>) item).get("item_content")))
                .toList();
    }

    public static Object language(Map<String, Object> block) {
        return content(block).get("code_language");
    }

    public static String html(Map<String, Object> block) {
        return (String) content(block).get("html");
    }

    public static String caption(Map<String, Object> block) {
        List<?> spans = (List<?>) content(block).get("table_caption");
        return spans.isEmpty() ? "" : spanText(spans);
    }

    private static Map<?, ?> content(Map<String, Object> block) {
        return (Map<?, ?>) block.get("content");
    }

    private static String spanText(Object spans) {
        return (String) ((Map<?, ?>) ((List<?>) spans).getFirst()).get("content");
    }
}
