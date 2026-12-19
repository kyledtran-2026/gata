package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * What opened a section.
 *
 * <p>CHAPTER, APPENDIX, SECTION, and NUMBERED come from the document's own numbering and have a
 * fixed depth. TITLED comes from a heading without a number (a MinerU title block such as
 * "FOREWORD" or a vendor manual's "Viewing Version Information"); it is placed one level below
 * the nearest numbered section, because nothing in the text says how deep it is. NAVIGATION is a
 * TITLED section that is a table of contents or list of figures, which retrieval should skip.
 *
 * <p>Stored in gata_sections.kind.
 */
@Catalogued(name = "sectionKind", description = "What opened a section of a document.", columns = "gata_sections.kind")
public enum SectionKind implements CodedValue {

    ROOT("Document",
            "The whole document: content before the first heading, and every section below it."),
    CHAPTER("Chapter",
            "A chapter heading, such as CHAPTER 6."),
    APPENDIX("Appendix",
            "An appendix heading, such as APPENDIX K."),
    SECTION("Section",
            "A heading with the keyword SECTION, such as SECTION 3."),
    NUMBERED("Numbered",
            "A heading numbered in the document's scheme, such as 6-4.3 or 4.2.1."),
    TITLED("Titled",
            "A heading without a number, placed one level below the nearest numbered section."),
    NAVIGATION("Navigation",
            "A table of contents or list of figures, which retrieval skips.");

    private final String label;
    private final String description;

    SectionKind(String label, String description) {
        this.label = label;
        this.description = description;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public String label() {
        return label;
    }

    @Override
    public String description() {
        return description;
    }

    public boolean structural() {
        return this == CHAPTER || this == APPENDIX || this == SECTION || this == NUMBERED;
    }
}
