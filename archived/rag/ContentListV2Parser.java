package local.kdt.gata.rag;

import local.kdt.gata.common.util.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.*;

/**
 * Parses MinerU content_list_v2.json into GataRagBlock / GataRagImage entities.
 *
 * Expected top-level shape:
 * [
 *   [ { "type": "...", "content": {...}, "bbox": [...] }, ... ],   // page 0
 *   [ ... ],                                                         // page 1
 *   ...
 * ]
 */
@Component
public class ContentListV2Parser {

    private static final Logger LOG = LoggerFactory.getLogger(ContentListV2Parser.class);

    private static final JsonMapper jsonMapper = JsonUtil.getJsonMapper();

    public static ContentListV2ParseResult parse(InputStream jsonStream,
                                          String documentFilename,
                                          String s3Folder) throws Exception {
        // Top level = list of pages; each page = list of blocks
        List<List<Map<String, Object>>> pages = jsonMapper.readValue(
                jsonStream, new TypeReference<List<List<Map<String, Object>>>>() {}
        );
        return buildResult(pages, documentFilename, s3Folder);
    }

    /**
     * Parse from a JSON string (useful for tests).
     */
    public static ContentListV2ParseResult parse(String json,
                                          String documentFilename,
                                          String s3Folder) throws Exception {
        List<List<Map<String, Object>>> pages = jsonMapper.readValue(
                json, new TypeReference<List<List<Map<String, Object>>>>() {}
        );
        return buildResult(pages, documentFilename, s3Folder);
    }

    private static ContentListV2ParseResult buildResult(List<List<Map<String, Object>>> pages,
                                                 String documentFilename, String s3Folder) {
        List<GataRagBlock> blocks = new ArrayList<>();
        List<GataRagImage> images = new ArrayList<>();

        if (pages == null) {
            pages = List.of();
        }

        for (int pageIdx = 0; pageIdx < pages.size(); pageIdx++) {
            List<Map<String, Object>> pageBlocks = pages.get(pageIdx);
            if (pageBlocks == null) continue;

            for (int blockIndex = 0; blockIndex < pageBlocks.size(); blockIndex++) {
                Map<String, Object> raw = pageBlocks.get(blockIndex);
                if (raw == null || raw.isEmpty()) continue;

                String type = asString(raw.get("type"));
                if (type == null || type.isBlank()) {
                    LOG.warn("Skipping block without type: page={}, index={}", pageIdx, blockIndex);
                    continue;
                }

                @SuppressWarnings("unchecked")
                Map<String, Object> content = raw.get("content") instanceof Map
                        ? (Map<String, Object>) raw.get("content")
                        : Map.of();

                List<Integer> bbox = extractBbox(raw.get("bbox"));

                String textContent = extractText(type, content);

                // Extra metadata we may want later
                Map<String, Object> meta = new LinkedHashMap<>();
                if (raw.containsKey("anchor")) {
                    meta.put("anchor", raw.get("anchor"));
                }
                if (raw.containsKey("sub_type")) {
                    meta.put("sub_type", raw.get("sub_type"));
                }

                GataRagBlock block = GataRagBlock.builder()
                        .id(UUID.randomUUID())
                        .filename(documentFilename)
                        .pageIdx(pageIdx)
                        .blockIndex(blockIndex)
                        .blockType(type)
                        .content(content)
                        .textContent(textContent)
                        .bbox(bbox)
                        .metadata(meta)
                        .build();
                blocks.add(block);

                // Also materialise image rows when type is image / table / chart that has a path
                if (isVisualBlock(type)) {
                    GataRagImage image = tryBuildImage(documentFilename, s3Folder,
                            pageIdx, type, content, bbox, meta);
                    if (image != null) {
                        images.add(image);
                    }
                }
            }
        }

        LOG.info("Parsed content_list_v2: filename={}, pages={}, blocks={}, images={}",
                documentFilename, pages.size(), blocks.size(), images.size());

        return ContentListV2ParseResult.builder()
                .documentFilename(documentFilename)
                .s3Folder(s3Folder)
                .blocks(blocks)
                .images(images)
                .pageCount(pages.size())
                .build();
    }

    // ------------------------------------------------------------------
    // Text extraction (covers the common v2 shapes)
    // ------------------------------------------------------------------

    private static String extractText(String type, Map<String, Object> content) {
        if (content == null || content.isEmpty()) return "";

        String value = switch (type.toLowerCase(Locale.ROOT)) {
            case "title" ->
                    joinSpans(content.get("title_content"));
            case "paragraph" ->
                    joinSpans(content.get("paragraph_content"));
            case "list", "index" ->
                    extractListText(content);
            case "image", "chart" ->
                    joinCaptions(content.get("image_caption"))
                            + " " + joinCaptions(content.get("image_footnote"));
            case "table" ->
                    joinCaptions(content.get("table_caption"))
                            + " " + asString(content.get("html"))
                            + " " + joinCaptions(content.get("table_footnote"));
            case "equation_interline", "equation" ->
                    asString(content.get("math_content"));
            case "code" ->
                    asString(content.get("code_content"))
                            + " " + joinCaptions(content.get("code_caption"));
            case "algorithm" ->
                    asString(content.get("algorithm_content"))
                            + " " + joinCaptions(content.get("algorithm_caption"));
            case "page_header", "page_footer", "page_number",
                 "page_aside_text", "page_footnote" ->
                    joinSpans(firstNonNull(
                            content.get("page_header_content"),
                            content.get("page_footer_content"),
                            content.get("page_number_content"),
                            content.get("page_aside_text_content"),
                            content.get("page_footnote_content"),
                            content.get("content")));
            default ->
                // fallback: try common keys or dump simple string values
                    fallbackText(content);
        };

        return value.trim();
    }

    private static String extractListText(Map<String, Object> content) {
        Object items = content.get("list_items");
        if (!(items instanceof List<?> list)) {
            return joinSpans(content.get("list_content"));
        }
        StringBuilder sb = new StringBuilder();
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                Object itemContent = m.get("item_content");
                if (itemContent != null) {
                    sb.append(joinSpans(itemContent)).append('\n');
                } else if (m.get("content") != null) {
                    sb.append(asString(m.get("content"))).append('\n');
                }
            } else if (item != null) {
                sb.append(item).append('\n');
            }
        }
        return sb.toString().trim();
    }

    /**
     * Joins span arrays of the form:
     * [ {"type":"text","content":"..."}, {"type":"equation_inline","content":"..."} ]
     */
    @SuppressWarnings("unchecked")
    private static String joinSpans(Object spansObj) {
        if (spansObj == null) return "";
        if (spansObj instanceof String s) return s;
        if (!(spansObj instanceof List<?> spans)) return asString(spansObj);

        StringBuilder sb = new StringBuilder();
        for (Object span : spans) {
            if (span instanceof Map<?, ?> m) {
                Object c = m.get("content");
                if (c instanceof List<?> children) {
                    // nested children (hyperlink etc.)
                    sb.append(joinSpans(children));
                } else if (c != null) {
                    sb.append(c);
                }
            } else if (span != null) {
                sb.append(span);
            }
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static String joinCaptions(Object captionsObj) {
        if (captionsObj == null) return "";
        if (captionsObj instanceof String s) return s;
        if (!(captionsObj instanceof List<?> list)) return asString(captionsObj);

        StringBuilder sb = new StringBuilder();
        for (Object item : list) {
            if (item instanceof Map) {
                sb.append(joinSpans(item)).append(' ');
            } else if (item != null) {
                sb.append(item).append(' ');
            }
        }
        return sb.toString().trim();
    }

    private static String fallbackText(Map<String, Object> content) {
        // Prefer known text-ish keys
        for (String key : List.of(
                "text", "content", "paragraph_content", "title_content",
                "html", "code_content", "math_content")) {
            if (content.containsKey(key)) {
                Object v = content.get(key);
                if (v instanceof List) return joinSpans(v);
                String s = asString(v);
                if (!s.isBlank()) return s;
            }
        }
        return "";
    }

    // ------------------------------------------------------------------
    // Image extraction
    // ------------------------------------------------------------------

    private static boolean isVisualBlock(String type) {
        String t = type.toLowerCase(Locale.ROOT);
        return t.equals("image") || t.equals("table") || t.equals("chart");
    }

    @SuppressWarnings("unchecked")
    private static GataRagImage tryBuildImage(String filename,
                                       String s3Folder,
                                       int pageIdx,
                                       String type,
                                       Map<String, Object> content,
                                       List<Integer> bbox,
                                       Map<String, Object> blockMeta) {
        String path = null;

        // Common v2 shapes
        Object imageSource = content.get("image_source");
        if (imageSource instanceof Map<?, ?> src) {
            path = asString(src.get("path"));
        }
        if (path == null || path.isBlank()) {
            path = asString(content.get("img_path"));          // older / pipeline style
        }
        if (path == null || path.isBlank()) {
            path = asString(content.get("path"));
        }
        if (path == null || path.isBlank()) {
            return null;   // table may have only HTML, no image
        }

        // Normalise path (often already "images/xxx.jpg")
        path = path.replace('\\', '/');
        if (path.startsWith("./")) path = path.substring(2);

        String caption = joinCaptions(content.get("image_caption"));
        if (caption.isBlank()) {
            caption = joinCaptions(content.get("table_caption"));
        }
        String footnote = joinCaptions(content.get("image_footnote"));
        if (footnote.isBlank()) {
            footnote = joinCaptions(content.get("table_footnote"));
        }

        String s3Key = null;
        if (s3Folder != null && !s3Folder.isBlank()) {
            String folder = s3Folder.endsWith("/") ? s3Folder : s3Folder + "/";
            s3Key = folder + path;
        }

        Map<String, Object> meta = new LinkedHashMap<>(blockMeta);
        meta.put("mineru_type", type);
        if (content.containsKey("table_type")) {
            meta.put("table_type", content.get("table_type"));
        }
        if (content.containsKey("table_nest_level")) {
            meta.put("table_nest_level", content.get("table_nest_level"));
        }
        if (content.containsKey("html")) {
            meta.put("has_html", true);
        }

        return GataRagImage.builder()
                .id(UUID.randomUUID())
                .filename(filename)
                .imagePath(path)
                .s3Key(s3Key)
                .caption(caption.isBlank() ? null : caption)
                .footnote(footnote.isBlank() ? null : footnote)
                .pageIdx(pageIdx)
                .bbox(bbox)
                .metadata(meta)
                .build();
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static List<Integer> extractBbox(Object bboxObj) {
        if (!(bboxObj instanceof List<?> list) || list.size() < 4) {
            return null;
        }
        List<Integer> out = new ArrayList<>(4);
        for (int i = 0; i < 4; i++) {
            Object v = list.get(i);
            if (v instanceof Number n) {
                out.add(n.intValue());
            } else {
                return null;
            }
        }
        return out;
    }

    private static String asString(Object o) {
        return o == null ? "" : o.toString().trim();
    }

    @SafeVarargs
    private static Object firstNonNull(Object... values) {
        for (Object v : values) {
            if (v != null) return v;
        }
        return null;
    }

    static void main(String...args) {
//        String filename = "Kyle_Dental_Statement.pdf";
//        Path testFile = Path.of("sample_files/Kyle_Dental_Statement_content_list_v2.json");
        String filename = "/wnr854t_setup_manual.pdf";
        Path testFile = Path.of("sample_files/wnr854t_setup_manual_content_list_v2.json");

        try (FileInputStream fis = new FileInputStream(testFile.toFile())) {
            ContentListV2ParseResult result = parse(fis,
                    filename,
                    "sample_files");
            System.out.println(result);
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }
}
