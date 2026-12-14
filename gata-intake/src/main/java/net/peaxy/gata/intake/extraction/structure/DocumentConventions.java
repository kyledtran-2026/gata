package net.peaxy.gata.intake.extraction.structure;

import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * How a family of documents marks its structure. This is the part of extraction that varies
 * between documents; MinerU's output format does not (all files share one schema).
 *
 * <p>An implementation only classifies text and names table columns. Layout rules (admonition
 * bodies, table continuations, merging split paragraphs) and the section tree itself are the same
 * for every document and live in {@link StructureBuilder}. The implementation in use is
 * {@code net.peaxy.gata.intake.extraction.profile.PatternConventions}, which reads its rules from an
 * extraction profile, so a new document family needs a new profile file, not new code.
 */
public interface DocumentConventions {

    /** Short name stored with the result, so it is visible which rules produced a structure. */
    String name();

    /** Meaning of a MinerU {@code title} block. */
    LineRole classifyTitle(String text);

    /** Meaning of a MinerU {@code paragraph} or {@code page_footnote} block. */
    LineRole classifyParagraph(String text);

    /**
     * The chapter or appendix a printed page label belongs to ("6" for "6-11", "K" for "K-3"), or
     * null when page labels do not carry structure. Lets the builder open a chapter or appendix
     * whose heading MinerU did not recognize.
     */
    @Nullable
    String chapterKeyOfPageLabel(String pageLabel);

    /** The heading to open when page labels show a new chapter or appendix that has no heading of its own. */
    LineRole.Heading chapterHeading(String chapterKey);

    /**
     * Whether a numbered heading with {@code candidatePrefix} ("6" of "6-4.1") is plausible while
     * the open chapter is {@code currentPrefix}. Rejects text that only looks like a heading, such
     * as a thread size "10-32 SCREWS" at the start of a paragraph in chapter 6.
     */
    boolean acceptsNumberPrefix(@Nullable String currentPrefix, String candidatePrefix);

    /**
     * Table column headings as the document family prints them, mapped to the names to store
     * ("QTYPERASSY" to "QTY PER ASSY"); matched ignoring case, spacing, and punctuation. Empty when
     * the family has none.
     */
    default Map<String, String> columnNames() {
        return Map.of();
    }
}
