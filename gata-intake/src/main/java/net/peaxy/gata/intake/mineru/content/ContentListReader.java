package net.peaxy.gata.intake.mineru.content;

import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Reads a {@code content_list_v2.json} into {@link ContentList}: MinerU's, or one step 210 wrote in
 * the same format.
 *
 * <p>Jackson parses the file into plain maps and lists, and this class walks them. Mapping straight
 * to records would need one union record with every field of every block type, because the shape
 * of {@code content} depends on {@code type}. Walking maps also keeps the class independent of
 * Jackson's tree API and lets tests build input from map literals.
 *
 * <p>The reader is lenient about content and strict about shape: a missing caption or an unknown
 * span type is tolerated, but a top level that is not a list of pages fails, because then the file
 * is not a content list at all and anything built from it would be wrong.
 *
 * <p>The origin is not in the file. The caller knows it from where the file is stored and passes
 * it in; the overloads without one read MinerU output.
 */
public final class ContentListReader {

    private ContentListReader() {
    }

    /** Reads MinerU output. */
    public static ContentList read(InputStream in, JsonMapper json) {
        return read(in, json, ContentList.Origin.MINERU);
    }

    public static ContentList read(InputStream in, JsonMapper json, ContentList.Origin origin) {
        Object tree;
        try {
            tree = json.readValue(in, Object.class);
        } catch (JacksonException e) {
            throw new ContentListException("content_list_v2.json is not valid JSON: " + e.getOriginalMessage(), e);
        }
        return fromTree(tree, origin);
    }

    /** Builds a MinerU content list from the parsed JSON: a list of pages, each a list of block objects. */
    public static ContentList fromTree(Object tree) {
        return fromTree(tree, ContentList.Origin.MINERU);
    }

    /**
     * Builds the content list from the parsed JSON. Element indexes are assigned here, in file
     * order, whatever the origin, so every step that reads the same file agrees on them.
     */
    public static ContentList fromTree(Object tree, ContentList.Origin origin) {
        if (!(tree instanceof List<?> pageNodes)) {
            throw new ContentListException("Expected a JSON array of pages at the top level");
        }
        List<ContentList.Page> pages = new ArrayList<>(pageNodes.size());
        int elementIndex = 0;
        for (int pageIdx = 0; pageIdx < pageNodes.size(); pageIdx++) {
            if (!(pageNodes.get(pageIdx) instanceof List<?> blockNodes)) {
                throw new ContentListException("Page " + pageIdx + " is not a JSON array of blocks");
            }
            List<Block> blocks = new ArrayList<>(blockNodes.size());
            for (Object node : blockNodes) {
                blocks.add(block(node, pageIdx, elementIndex++));
            }
            pages.add(new ContentList.Page(pageIdx, blocks));
        }
        return new ContentList(pages, origin);
    }

    private static Block block(Object node, int pageIdx, int elementIndex) {
        if (!(node instanceof Map<?, ?> map) || !(map.get("type") instanceof String type)) {
            throw new ContentListException("Block " + elementIndex + " on page " + pageIdx + " has no type");
        }
        ElementRef ref = new ElementRef(pageIdx, elementIndex, bbox(map.get("bbox")));
        Map<?, ?> c = map.get("content") instanceof Map<?, ?> m ? m : Map.of();
        return switch (type) {
            case "paragraph" -> new Block.Paragraph(ref, spans(c.get("paragraph_content")));
            case "title" -> new Block.Title(ref, spans(c.get("title_content")), integer(c.get("level"), 0));
            case "list" -> new Block.ListBlock(ref,
                    "reference_list".equals(c.get("list_type")) ? Block.ListKind.REFERENCE : Block.ListKind.TEXT,
                    items(c.get("list_items")));
            case "index" -> new Block.IndexBlock(ref, items(c.get("list_items")));
            case "table" -> new Block.Table(ref, imagePath(c), spans(c.get("table_caption")),
                    spans(c.get("table_footnote")), string(c.get("html")), string(c.get("table_type")));
            case "image" -> new Block.Image(ref, imagePath(c), spans(c.get("image_caption")),
                    spans(c.get("image_footnote")));
            case "chart" -> new Block.Chart(ref, imagePath(c), string(c.get("content")),
                    spans(c.get("chart_caption")), spans(c.get("chart_footnote")));
            case "equation_interline" -> new Block.Equation(ref, string(c.get("math_content")),
                    string(c.get("math_type")), imagePath(c));
            case "code" -> new Block.Code(ref, Block.CodeKind.CODE, nullableString(c.get("code_language")),
                    spans(c.get("code_caption")), spans(c.get("code_content")), spans(c.get("code_footnote")));
            case "algorithm" -> new Block.Code(ref, Block.CodeKind.ALGORITHM, null,
                    spans(c.get("algorithm_caption")), spans(c.get("algorithm_content")),
                    spans(c.get("algorithm_footnote")));
            case "seal" -> new Block.Seal(ref, imagePath(c), spans(c.get("seal_content")));
            case "page_header" -> furniture(ref, Block.FurnitureKind.HEADER, c, type);
            case "page_footer" -> furniture(ref, Block.FurnitureKind.FOOTER, c, type);
            case "page_number" -> furniture(ref, Block.FurnitureKind.PAGE_NUMBER, c, type);
            case "page_aside_text" -> furniture(ref, Block.FurnitureKind.ASIDE, c, type);
            case "page_footnote" -> furniture(ref, Block.FurnitureKind.FOOTNOTE, c, type);
            default -> new Block.Unknown(ref, type, anyText(c, type));
        };
    }

    private static Block furniture(ElementRef ref, Block.FurnitureKind kind, Map<?, ?> c, String type) {
        return new Block.PageFurniture(ref, kind, spans(c.get(type + "_content")));
    }

    /** For unknown types: the {@code <type>_content} field if present, else any span list found. */
    private static RichText anyText(Map<?, ?> c, String type) {
        if (c.get(type + "_content") != null) {
            return spans(c.get(type + "_content"));
        }
        return c.values().stream()
                .filter(v -> v instanceof List<?> l && !l.isEmpty() && l.getFirst() instanceof Map<?, ?> m
                        && m.containsKey("content"))
                .map(ContentListReader::spans)
                .findFirst()
                .orElse(RichText.EMPTY);
    }

    private static RichText spans(@Nullable Object node) {
        if (!(node instanceof List<?> list) || list.isEmpty()) {
            return RichText.EMPTY;
        }
        List<Span> spans = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> m && m.get("content") instanceof String content) {
                spans.add("equation_inline".equals(m.get("type")) ? new Span.InlineMath(content) : new Span.Text(content));
            }
        }
        return new RichText(spans);
    }

    private static List<RichText> items(@Nullable Object node) {
        if (!(node instanceof List<?> list)) {
            return List.of();
        }
        List<RichText> items = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                items.add(spans(m.get("item_content")));
            }
        }
        return items;
    }

    private static @Nullable String imagePath(Map<?, ?> c) {
        return c.get("image_source") instanceof Map<?, ?> source ? nullableString(source.get("path")) : null;
    }

    private static BBox bbox(@Nullable Object node) {
        if (node instanceof List<?> l && l.size() == 4 && l.stream().allMatch(Number.class::isInstance)) {
            return new BBox(((Number) l.get(0)).intValue(), ((Number) l.get(1)).intValue(),
                    ((Number) l.get(2)).intValue(), ((Number) l.get(3)).intValue());
        }
        return BBox.NONE;
    }

    private static String string(@Nullable Object node) {
        return node instanceof String s ? s : "";
    }

    private static @Nullable String nullableString(@Nullable Object node) {
        return node instanceof String s && !s.isBlank() ? s : null;
    }

    private static int integer(@Nullable Object node, int fallback) {
        return node instanceof Number n ? n.intValue() : fallback;
    }
}