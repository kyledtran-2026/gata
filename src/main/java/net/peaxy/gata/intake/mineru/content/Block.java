package net.peaxy.gata.intake.mineru.content;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * One block of {@code content_list_v2.json}, read faithfully: every MinerU block type has its own
 * record and nothing is dropped, merged, or reinterpreted here. Deciding what a block means
 * (a "title" that is really a DANGER label, a "page_footnote" that is really step b.) is the
 * structure layer's job, so this model can be shared by every step that reads MinerU output.
 *
 * <p>The interface is sealed so that switches over blocks are exhaustive: when MinerU adds a block
 * type and a record is added here, the compiler lists every place that must handle it. Until then
 * an unknown type arrives as {@link Unknown} with whatever text it carried.
 */
public sealed interface Block {

    ElementRef ref();

    /** {@code paragraph}: body text. */
    record Paragraph(ElementRef ref, RichText text) implements Block {
    }

    /**
     * {@code title}. MinerU's {@code level} is 1 or 2 in practice and does not reflect the document's
     * hierarchy, so the structure layer does not depend on it.
     */
    record Title(ElementRef ref, RichText text, int level) implements Block {
    }

    /** {@code list}: bulleted text list ({@code text_list}) or bibliography ({@code reference_list}). */
    record ListBlock(ElementRef ref, ListKind kind, List<RichText> items) implements Block {
        public ListBlock {
            items = List.copyOf(items);
        }
    }

    /** {@code index}: table of contents, list of figures, or cover-page lines; one entry per printed line. */
    record IndexBlock(ElementRef ref, List<RichText> entries) implements Block {
        public IndexBlock {
            entries = List.copyOf(entries);
        }
    }

    /**
     * {@code table}. {@code html} is empty when MinerU merged this fragment into an earlier table on a
     * previous page, and also when it failed to recognize the table; the structure layer tells the two apart.
     */
    record Table(ElementRef ref, @Nullable String imagePath, RichText caption, RichText footnote,
                 String html, String tableType) implements Block {
    }

    /** {@code image}: picture with optional caption and footnote. */
    record Image(ElementRef ref, @Nullable String imagePath, RichText caption, RichText footnote) implements Block {
    }

    /** {@code chart}: drawing or plot. {@code content} has been empty in every file seen so far. */
    record Chart(ElementRef ref, @Nullable String imagePath, String content, RichText caption,
                 RichText footnote) implements Block {
    }

    /** {@code equation_interline}: display formula. */
    record Equation(ElementRef ref, String math, String mathType, @Nullable String imagePath) implements Block {
    }

    /** {@code code} or {@code algorithm}: preformatted text. */
    record Code(ElementRef ref, CodeKind kind, @Nullable String language, RichText caption, RichText body,
                RichText footnote) implements Block {
    }

    /** {@code seal}: stamp or seal, with any text MinerU read from it. */
    record Seal(ElementRef ref, @Nullable String imagePath, RichText text) implements Block {
    }

    /**
     * {@code page_header}, {@code page_footer}, {@code page_number}, {@code page_aside_text}, and
     * {@code page_footnote}: text MinerU placed outside the page body.
     */
    record PageFurniture(ElementRef ref, FurnitureKind kind, RichText text) implements Block {
    }

    /** A block type this version of GATA does not know. */
    record Unknown(ElementRef ref, String type, RichText text) implements Block {
    }

    enum ListKind {
        TEXT,
        REFERENCE
    }

    enum CodeKind {
        CODE,
        ALGORITHM
    }

    enum FurnitureKind {
        HEADER,
        FOOTER,
        PAGE_NUMBER,
        ASIDE,
        FOOTNOTE
    }
}
