package net.peaxy.gata.intake.mineru.content;

import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Reads MinerU 4's {@code structured_content.json}, the document model its HTTP API returns, into
 * the same {@link ContentList} that {@link ContentListReader} makes from a MinerU 3
 * {@code content_list_v2.json}. Every step after parsing works on {@link ContentList}, so this
 * class is the only place that knows the MinerU 4 format.
 *
 * <p><b>Shape.</b> {@code {"pages": [{"page_idx": 0, "blocks": [...]}], "metadata": {...}}}. Each
 * block has a {@code type}, an optional {@code bbox} on a 0..1 scale (none for Office and HTML
 * files, which have no layout), and its {@code content} as Markdown: inline Markdown for text and
 * titles ({@link InlineMarkdown}), a Markdown list, or a table as a pipe table or as HTML when it
 * has merged cells ({@link MarkdownBlocks}). Tables, images, charts and code carry
 * {@code captions}, {@code footnotes} and an {@code image_source} path inside the result ZIP.
 *
 * <p><b>Element indexes.</b> Blocks are numbered in file order across pages, as
 * {@link ContentListReader} numbers them. MinerU 4 lists the same blocks in the same order in
 * Structured Content and in its content lists, so an element index means the same block whichever
 * file a run was read from.
 *
 * <p><b>Mapping.</b> {@code doc_title} and {@code paragraph_title} are titles with MinerU's level;
 * {@code text} and {@code ref_text} paragraphs; {@code header}, {@code footer},
 * {@code page_number}, {@code aside_text} and {@code page_footnote} page furniture. A type this
 * class does not know is kept as {@link Block.Unknown} with its text, so content is never lost.
 *
 * <p>Like {@link ContentListReader}, it is lenient about content and strict about shape: a
 * missing caption is tolerated, but a file without a {@code pages} array fails.
 */
public final class StructuredContentReader {

    /** The file name in MinerU 4's result ZIP. */
    public static final String FILE_NAME = "structured_content.json";

    private StructuredContentReader() {
    }

    public static ContentList read(InputStream in, JsonMapper json) {
        Object tree;
        try {
            tree = json.readValue(in, Object.class);
        } catch (JacksonException e) {
            throw new ContentListException(FILE_NAME + " is not valid JSON: " + e.getOriginalMessage(), e);
        }
        return fromTree(tree);
    }

    /**
     * Builds the content list. Pages are placed by {@code page_idx}, and a page MinerU left out is
     * an empty page, so the list index equals the page index as {@link ContentList} requires.
     */
    public static ContentList fromTree(Object tree) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("pages") instanceof List<?> pageNodes)) {
            throw new ContentListException("Expected a JSON object with a \"pages\" array");
        }
        List<ContentList.Page> pages = new ArrayList<>(pageNodes.size());
        int elementIndex = 0;
        for (int position = 0; position < pageNodes.size(); position++) {
            if (!(pageNodes.get(position) instanceof Map<?, ?> page) || !(page.get("blocks") instanceof List<?> blockNodes)) {
                throw new ContentListException("Page " + position + " has no \"blocks\" array");
            }
            int pageIdx = page.get("page_idx") instanceof Number number ? number.intValue() : position;
            if (pageIdx < pages.size()) {
                throw new ContentListException("Page index " + pageIdx + " is out of order");
            }
            while (pages.size() < pageIdx) {
                pages.add(new ContentList.Page(pages.size(), List.of()));
            }
            List<Block> blocks = new ArrayList<>(blockNodes.size());
            for (Object node : blockNodes) {
                blocks.add(block(node, pageIdx, elementIndex++));
            }
            pages.add(new ContentList.Page(pageIdx, blocks));
        }
        return new ContentList(pages, ContentList.Origin.MINERU);
    }

    /** The MinerU version that produced the file ({@code metadata.producer.version}), or null. */
    public static @Nullable String producerVersion(Object tree) {
        if (tree instanceof Map<?, ?> root && root.get("metadata") instanceof Map<?, ?> metadata
                && metadata.get("producer") instanceof Map<?, ?> producer && producer.get("version") instanceof String v) {
            return v;
        }
        return null;
    }

    private static Block block(Object node, int pageIdx, int elementIndex) {
        if (!(node instanceof Map<?, ?> map) || !(map.get("type") instanceof String type)) {
            throw new ContentListException("Block " + elementIndex + " on page " + pageIdx + " has no type");
        }
        ElementRef ref = new ElementRef(pageIdx, elementIndex, bbox(map.get("bbox")));
        String content = string(map.get("content"));
        return switch (type) {
            case "doc_title", "paragraph_title" -> new Block.Title(ref, InlineMarkdown.parse(content), integer(map.get("level"), 0));
            case "text", "ref_text" -> new Block.Paragraph(ref, InlineMarkdown.parse(content));
            case "list" -> new Block.ListBlock(ref,
                    "ref_text".equals(map.get("sub_type")) ? Block.ListKind.REFERENCE : Block.ListKind.TEXT,
                    MarkdownBlocks.listItems(content));
            case "index" -> new Block.IndexBlock(ref, MarkdownBlocks.lineEntries(content));
            case "table" -> {
                String html = MarkdownBlocks.tableHtml(content);
                yield new Block.Table(ref, imageSource(map), annotations(map.get("captions")),
                        annotations(map.get("footnotes")), html, MarkdownBlocks.tableType(html));
            }
            case "image" -> new Block.Image(ref, imageSource(map), annotations(map.get("captions")),
                    annotations(map.get("footnotes")));
            case "chart" -> new Block.Chart(ref, imageSource(map), textOf(content), annotations(map.get("captions")),
                    annotations(map.get("footnotes")));
            case "equation" -> new Block.Equation(ref, MarkdownBlocks.displayMath(content), "latex", imageSource(map));
            case "code" -> new Block.Code(ref,
                    String.valueOf(map.get("sub_type")).contains("algorithm") ? Block.CodeKind.ALGORITHM : Block.CodeKind.CODE,
                    MarkdownBlocks.codeLanguage(content), annotations(map.get("captions")),
                    RichText.of(MarkdownBlocks.codeBody(content)), annotations(map.get("footnotes")));
            case "header" -> furniture(ref, Block.FurnitureKind.HEADER, content);
            case "footer" -> furniture(ref, Block.FurnitureKind.FOOTER, content);
            case "page_number" -> furniture(ref, Block.FurnitureKind.PAGE_NUMBER, content);
            case "aside_text" -> furniture(ref, Block.FurnitureKind.ASIDE, content);
            case "page_footnote" -> furniture(ref, Block.FurnitureKind.FOOTNOTE, content);
            default -> new Block.Unknown(ref, type, InlineMarkdown.parse(content));
        };
    }

    private static Block furniture(ElementRef ref, Block.FurnitureKind kind, String content) {
        return new Block.PageFurniture(ref, kind, InlineMarkdown.parse(content));
    }

    /**
     * Captions or footnotes: one span per entry, in MinerU's order. The structure layer reads a
     * caption span by span to find "Table 7-8" and "Figure 2-1" labels, as it does MinerU 3's
     * caption spans, so each entry stays one span of plain text.
     */
    private static RichText annotations(@Nullable Object node) {
        if (!(node instanceof List<?> list) || list.isEmpty()) {
            return RichText.EMPTY;
        }
        List<Span> spans = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> m && m.get("content") instanceof String s) {
                String text = InlineMarkdown.parse(s).plain();
                if (!text.isBlank()) {
                    spans.add(new Span.Text(text));
                }
            }
        }
        return spans.isEmpty() ? RichText.EMPTY : new RichText(spans);
    }

    /** A chart body that is only a picture reference has no text. */
    private static String textOf(String content) {
        return content.strip().startsWith("![") ? "" : InlineMarkdown.parse(content).plain();
    }

    private static @Nullable String imageSource(Map<?, ?> map) {
        return map.get("image_source") instanceof String s && !s.isBlank() ? s.strip() : null;
    }

    /**
     * MinerU 4 gives boxes as fractions of the page; GATA's layout rules use MinerU 3's 0..1000
     * page scale, so they are scaled. Office and HTML blocks have no box.
     */
    static BBox bbox(@Nullable Object node) {
        if (node instanceof List<?> l && l.size() == 4 && l.stream().allMatch(Number.class::isInstance)) {
            return new BBox(scale(l.get(0)), scale(l.get(1)), scale(l.get(2)), scale(l.get(3)));
        }
        return BBox.NONE;
    }

    private static int scale(Object value) {
        return (int) Math.round(((Number) value).doubleValue() * 1000);
    }

    private static String string(@Nullable Object node) {
        return node instanceof String s ? s : "";
    }

    private static int integer(@Nullable Object node, int fallback) {
        return node instanceof Number n ? n.intValue() : fallback;
    }
}
