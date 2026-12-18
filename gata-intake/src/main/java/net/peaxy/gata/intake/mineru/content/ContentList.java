package net.peaxy.gata.intake.mineru.content;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * A whole {@code content_list_v2.json}: one entry per page of the source document, including pages
 * that produced no blocks (blank and many foldout pages), so the list index equals {@code page_idx}.
 *
 * <p>Two steps write content lists in this format. Step 200 stores MinerU's, read from page images.
 * Step 210 writes one from a Markdown, text, CSV, or spreadsheet file, which carries its author's
 * own structure. {@link #origin()} says which, because three rules differ for an authored list: a
 * title's level is its section depth, a table's first row is its header, and the file has no pages.
 *
 * @param origin who wrote the list. The loader sets it from where the file is stored; it is never
 *               read from the file, so the format stays exactly MinerU's.
 */
public record ContentList(List<Page> pages, Origin origin) {

    public enum Origin {
        /** Step 200: MinerU's reading of page images. Title levels and boxes are guesses; pages are real pages. */
        MINERU,
        /**
         * Step 210: written from a file's own structure. Title levels are the author's, blocks have no
         * boxes, and the whole file is page 0.
         */
        AUTHORED
    }

    public ContentList {
        pages = List.copyOf(pages);
        Objects.requireNonNull(origin, "origin");
    }

    /** A MinerU content list: what step 200 stores and what tests build unless they say otherwise. */
    public ContentList(List<Page> pages) {
        this(pages, Origin.MINERU);
    }

    public record Page(int pageIdx, List<Block> blocks) {
        public Page {
            blocks = List.copyOf(blocks);
        }
    }

    /** Whether step 210 wrote this list from a file's own structure. */
    public boolean authored() {
        return origin == Origin.AUTHORED;
    }

    /** Every block in file order, which is also {@link ElementRef#elementIndex()} order. */
    public Stream<Block> blocks() {
        return pages.stream().flatMap(p -> p.blocks().stream());
    }

    public int blockCount() {
        return pages.stream().mapToInt(p -> p.blocks().size()).sum();
    }
}