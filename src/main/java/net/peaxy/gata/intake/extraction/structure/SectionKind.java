package net.peaxy.gata.intake.extraction.structure;

/**
 * What opened a section.
 *
 * <p>CHAPTER, APPENDIX, SECTION, and NUMBERED come from the document's own numbering and have a
 * fixed depth. TITLED comes from a heading without a number (a MinerU title block such as
 * "FOREWORD" or a vendor manual's "Viewing Version Information"); it is placed one level below
 * the nearest numbered section, because nothing in the text says how deep it is. NAVIGATION is a
 * TITLED section that is a table of contents or list of figures, which retrieval should skip.
 */
public enum SectionKind {
    ROOT,
    CHAPTER,
    APPENDIX,
    SECTION,
    NUMBERED,
    TITLED,
    NAVIGATION;

    public boolean structural() {
        return this == CHAPTER || this == APPENDIX || this == SECTION || this == NUMBERED;
    }
}
