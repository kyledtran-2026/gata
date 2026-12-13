package net.peaxy.gata.intake.extraction.structure;

import org.jspecify.annotations.Nullable;

/**
 * What a title or paragraph means in the document, as decided by {@link DocumentConventions}.
 * MinerU's block type is only a hint: in the AWE manuals most "title" blocks are DANGER labels and
 * most real headings are the first words of a "paragraph".
 */
public sealed interface LineRole {

    /**
     * A heading.
     *
     * @param kind   what kind of section it opens
     * @param depth  depth in the section tree for structural kinds (chapter 1, section 2, "6-1" 3,
     *               "6-1.1" 4, ...); ignored for TITLED and NAVIGATION, which the builder places
     * @param number the heading's number as printed ("6-4.1", "B", "II"), if any
     * @param title  the heading text without its number
     * @param runIn  body text that followed the heading in the same block ("6-4.1 General. The
     *               following ..." puts "The following ..." here); empty when there was none
     */
    record Heading(SectionKind kind, int depth, @Nullable String number, String title, String runIn)
            implements LineRole {
    }

    /** A DANGER/WARNING/... label; {@code inlineText} holds the text after "NOTE:" when it was on the same line. */
    record Admonition(AdmonitionKind kind, String inlineText) implements LineRole {
    }

    /** "- Continued", "FOREWORD - Continued": the section carries on from the previous page. */
    record Continuation(String baseTitle) implements LineRole {
    }

    /** "Table 7-215 ..." detected as a title: the caption of the table or figure that follows. */
    record CaptionLine(Caption caption) implements LineRole {
    }

    /** Text with no value for retrieval, such as "INTENTIONALLY LEFT BLANK" or an index letter. */
    record Noise(String reason) implements LineRole {
    }

    /** Ordinary body text, including procedure steps ("a.", "(1)"). */
    record Body() implements LineRole {
    }

    Body BODY = new Body();
}
