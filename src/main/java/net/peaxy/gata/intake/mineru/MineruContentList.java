package net.peaxy.gata.intake.mineru;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import net.peaxy.gata.intake.objectstore.ObjectKeys;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * MinerU's {@code {name}_content_list.json}: the document as a flat list of blocks in reading order
 * (text, headings, images, tables, equations), each with its page and bounding box.
 *
 * <p>This is the file later steps read, rather than the middle JSON, because it is already in
 * reading order with captions attached to their images. Only the fields GATA uses are mapped;
 * anything else in the file is ignored, so newer MinerU versions that add fields still parse.
 *
 * @param blocks the blocks in file order; a block's index in this list is its element index
 */
public record MineruContentList(List<Block> blocks) {

    public MineruContentList {
        blocks = List.copyOf(blocks);
    }

    /**
     * One block. Captions and footnotes are lists in current MinerU versions; older versions used
     * {@code img_caption} and {@code img_footnote}, and a single string is accepted as a list of one.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Block(
            String type,
            @Nullable String text,
            @JsonProperty("text_level") @Nullable Integer textLevel,
            @JsonProperty("img_path") @Nullable String imgPath,
            @JsonProperty("image_caption") @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
            @Nullable List<String> imageCaption,
            @JsonProperty("img_caption") @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
            @Nullable List<String> imgCaption,
            @JsonProperty("image_footnote") @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
            @Nullable List<String> imageFootnote,
            @JsonProperty("img_footnote") @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
            @Nullable List<String> imgFootnote,
            @Nullable List<Double> bbox,
            @JsonProperty("page_idx") @Nullable Integer pageIdx) {

        public boolean isImage() {
            return "image".equals(type) && imgPath != null && !imgPath.isBlank();
        }

        public boolean isHeading() {
            return "text".equals(type) && textLevel != null && textLevel > 0 && hasText();
        }

        /**
         * Paragraphs and headings. Page headers, footers, and page numbers have their own types
         * (header, footer, page_number) when MinerU includes them, so they are not body text.
         */
        public boolean isBodyText() {
            return "text".equals(type) && hasText();
        }

        public @Nullable String caption() {
            return join(imageCaption != null ? imageCaption : imgCaption);
        }

        public @Nullable String footnote() {
            return join(imageFootnote != null ? imageFootnote : imgFootnote);
        }

        private boolean hasText() {
            return text != null && !text.isBlank();
        }

        private static @Nullable String join(@Nullable List<String> parts) {
            if (parts == null) {
                return null;
            }
            String joined = parts.stream().filter(Objects::nonNull).map(String::strip)
                    .filter(s -> !s.isEmpty()).collect(Collectors.joining(" "));
            return joined.isEmpty() ? null : joined;
        }
    }

    /**
     * Key of the content list for a run. MinerU names its files after the submitted file name, and
     * the parse step submits {@code {document object name}.{ext}}.
     */
    public static String key(String runPrefix, String documentObjectName) {
        return ObjectKeys.mineruPrefix(runPrefix) + documentObjectName + "_content_list.json";
    }

    /** @throws tools.jackson.core.JacksonException if the file is not a JSON array of blocks */
    public static MineruContentList read(InputStream in, JsonMapper json) {
        Block[] blocks = json.readValue(in, Block[].class);
        return new MineruContentList(Arrays.asList(blocks));
    }

    /**
     * The heading path in effect at each block, for example "2 Installation > 2.1 Cabling". A
     * heading at level n replaces any heading at level n or deeper. A heading's own path includes itself.
     *
     * @return one entry per block; null where no heading has been seen yet
     */
    public List<@Nullable String> sectionPaths() {
        Deque<Heading> stack = new ArrayDeque<>();
        List<@Nullable String> paths = new ArrayList<>(blocks.size());
        for (Block b : blocks) {
            if (b.isHeading()) {
                while (!stack.isEmpty() && stack.peekLast().level() >= b.textLevel()) {
                    stack.removeLast();
                }
                stack.addLast(new Heading(b.textLevel(), b.text().strip()));
            }
            paths.add(stack.isEmpty() ? null
                    : stack.stream().map(Heading::text).collect(Collectors.joining(" > ")));
        }
        return paths;
    }

    /**
     * Body text just before and just after the block at {@code index}, closest first, each side up
     * to {@code charsPerSide}. Whole blocks are taken; the one that crosses the limit is the last.
     *
     * @return null when there is no body text around the block
     */
    public @Nullable String nearbyText(int index, int charsPerSide) {
        List<String> before = new ArrayList<>();
        int used = 0;
        for (int i = index - 1; i >= 0 && used < charsPerSide; i--) {
            Block b = blocks.get(i);
            if (b.isBodyText()) {
                before.addFirst(b.text().strip());
                used += b.text().length();
            }
        }
        List<String> after = new ArrayList<>();
        used = 0;
        for (int i = index + 1; i < blocks.size() && used < charsPerSide; i++) {
            Block b = blocks.get(i);
            if (b.isBodyText()) {
                after.add(b.text().strip());
                used += b.text().length();
            }
        }
        String text = Stream.concat(before.stream(), after.stream()).collect(Collectors.joining("\n"));
        return text.isEmpty() ? null : text;
    }

    private record Heading(int level, String text) {
    }
}