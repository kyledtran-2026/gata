package net.peaxy.gata.intake.mineru.content;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Texts that stand in for MinerU's text of some blocks, written by step {@code reread_text} (205)
 * to {@code <run prefix>textlayer/replacements.json} and applied when a content list is loaded.
 *
 * <p>MinerU's own output stays as it was delivered, so the replacement can be compared, dropped,
 * or written again without parsing the document again. Element indexes are not touched: a
 * replacement changes a block's text, never which blocks there are, so every step that points at a
 * block by index (images, tables, chunk provenance) still points at the same one.
 *
 * <p>Only blocks whose whole text is one field are replaced: paragraphs, titles, and page furniture.
 * The new text is plain, without formulas; blocks with formulas are never replaced.
 *
 * @param version      format of the file, {@value #VERSION}
 * @param source       where the texts come from: {@code PDFBOX} (the PDF's text layer)
 * @param replacements one per replaced block, in document order
 */
public record TextReplacements(int version, String source, List<Replacement> replacements) {

    public static final int VERSION = 1;
    /** Folder under the run's prefix; step 205 empties it before writing. */
    public static final String FOLDER = "textlayer/";
    public static final String FILE_NAME = "replacements.json";

    /**
     * @param elementIndex the block's index in the content list, as {@link ElementRef#elementIndex()}
     * @param text         the text that replaces MinerU's
     */
    public record Replacement(int elementIndex, String text) {
    }

    public TextReplacements {
        replacements = List.copyOf(replacements);
    }

    /** Where step 205 stores the file for a run. The run prefix ends with "/". */
    public static String key(String runPrefix) {
        return folder(runPrefix) + FILE_NAME;
    }

    public static String folder(String runPrefix) {
        return runPrefix + FOLDER;
    }

    /**
     * The list with each replaced block's text swapped. A replacement for an index that is not a
     * paragraph, title, or page furniture is ignored, so a file written by another build can never
     * change a table, a list, or an image.
     */
    public ContentList applyTo(ContentList list) {
        if (replacements.isEmpty()) {
            return list;
        }
        Map<Integer, String> byIndex = new HashMap<>();
        replacements.forEach(r -> byIndex.put(r.elementIndex(), r.text()));
        List<ContentList.Page> pages = new ArrayList<>(list.pages().size());
        for (ContentList.Page page : list.pages()) {
            List<Block> blocks = new ArrayList<>(page.blocks().size());
            for (Block block : page.blocks()) {
                String text = byIndex.get(block.ref().elementIndex());
                blocks.add(text == null ? block : replaced(block, RichText.of(text)));
            }
            pages.add(new ContentList.Page(page.pageIdx(), blocks));
        }
        return new ContentList(pages, list.origin());
    }

    private static Block replaced(Block block, RichText text) {
        return switch (block) {
            case Block.Paragraph p -> new Block.Paragraph(p.ref(), text);
            case Block.Title t -> new Block.Title(t.ref(), text, t.level());
            case Block.PageFurniture f -> new Block.PageFurniture(f.ref(), f.kind(), text);
            case Block.ListBlock l -> l;
            case Block.IndexBlock i -> i;
            case Block.Table t -> t;
            case Block.Image i -> i;
            case Block.Chart c -> c;
            case Block.Equation e -> e;
            case Block.Code c -> c;
            case Block.Seal s -> s;
            case Block.Unknown u -> u;
        };
    }
}
