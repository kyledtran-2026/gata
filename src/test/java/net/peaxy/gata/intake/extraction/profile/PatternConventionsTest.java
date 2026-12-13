package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.extraction.structure.AdmonitionKind;
import net.peaxy.gata.intake.extraction.structure.LineRole;
import net.peaxy.gata.intake.extraction.structure.SectionKind;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The mil-std profile reproduces the rules of the AWE manuals. */
class PatternConventionsTest {

    private final PatternConventions conventions = TestProfiles.MIL_STD;

    @Test
    void runInHeadingInAParagraphIsSplitFromItsBody() {
        LineRole.Heading h = assertInstanceOf(LineRole.Heading.class, conventions.classifyParagraph(
                "6-10.1.1.2 Main Deck Flush Hatch Dog Wedge. Perform the following procedure to remove the wedge."));

        assertEquals(SectionKind.NUMBERED, h.kind());
        assertEquals("6-10.1.1.2", h.number());
        assertEquals(6, h.depth()); // chapter 1, section 2, then one level per number part
        assertEquals("Main Deck Flush Hatch Dog Wedge", h.title());
        assertEquals("Perform the following procedure to remove the wedge.", h.runIn());
    }

    @Test
    void titleEndsAfterAnAbbreviationOnlyWhenTheSentenceDoes() {
        LineRole.Heading h = assertInstanceOf(LineRole.Heading.class,
                conventions.classifyParagraph("1-4.2 Lower Stage No. 1 Hatch. The hatch is ..."));

        assertEquals("Lower Stage No. 1 Hatch", h.title());
    }

    @Test
    void faultCodeHeadingsAreNumberedHeadings() {
        LineRole.Heading h = assertInstanceOf(LineRole.Heading.class, conventions.classifyParagraph(
                "5-5.484 E609-VEHICLE PINNING SECONDARY A/D DRIVE HARDWARE FAULTED, RESET POWER TO DRIVE 52121-DSD. The secondary drive ..."));

        assertEquals("E609-VEHICLE PINNING SECONDARY A/D DRIVE HARDWARE FAULTED, RESET POWER TO DRIVE 52121-DSD", h.title());
    }

    @Test
    void letterPrefixNeedsAPeriodOrASubparagraph() {
        assertInstanceOf(LineRole.Heading.class, conventions.classifyTitle("B-3. INTRODUCTION."));
        assertInstanceOf(LineRole.Heading.class, conventions.classifyParagraph("B-4.1 Operations Requirements. The following ..."));
        assertInstanceOf(LineRole.Body.class, conventions.classifyParagraph("RS-485 Interface wiring is shown below."));
    }

    @Test
    void capitalizedChapterAndAppendixAreStructureButTitleCaseIsAVendorHeading() {
        LineRole.Heading chapter = assertInstanceOf(LineRole.Heading.class, conventions.classifyTitle("CHAPTER 6"));
        assertEquals(SectionKind.CHAPTER, chapter.kind());
        assertEquals("6", chapter.number());

        LineRole.Heading appendix = assertInstanceOf(LineRole.Heading.class, conventions.classifyTitle("APPENDIX 0"));
        assertEquals("O", appendix.number()); // OCR read the letter O as a zero

        LineRole.Heading vendor = assertInstanceOf(LineRole.Heading.class, conventions.classifyTitle("Chapter 2"));
        assertEquals(SectionKind.TITLED, vendor.kind());
    }

    @Test
    void sectionNumeralSurvivesALostSpace() {
        LineRole.Heading s = assertInstanceOf(LineRole.Heading.class, conventions.classifyTitle("SECTION IIGROUP ASSEMBLY PARTS LISTS"));

        assertEquals("II", s.number());
        assertEquals("SECTION II GROUP ASSEMBLY PARTS LISTS", s.title());
    }

    @Test
    void admonitionLabelsIncludingTheIconReadAsA() {
        assertEquals(AdmonitionKind.DANGER, assertInstanceOf(LineRole.Admonition.class, conventions.classifyTitle("ADANGER")).kind());
        assertEquals(AdmonitionKind.NOTE, assertInstanceOf(LineRole.Admonition.class, conventions.classifyTitle("Notes:")).kind());
        assertEquals(AdmonitionKind.ATTENTION, assertInstanceOf(LineRole.Admonition.class, conventions.classifyTitle("ATTENTION")).kind());

        LineRole.Admonition inline = assertInstanceOf(LineRole.Admonition.class,
                conventions.classifyParagraph("Caution: Some of the commands are for debugging only."));
        assertEquals("Some of the commands are for debugging only.", inline.inlineText());
    }

    @Test
    void continuationTitles() {
        assertEquals("FOREWORD", assertInstanceOf(LineRole.Continuation.class, conventions.classifyTitle("FOREWORD - Continued")).baseTitle());
        assertEquals("", assertInstanceOf(LineRole.Continuation.class, conventions.classifyTitle("- Continued")).baseTitle());
        assertEquals("SECTION II REPAIR",
                assertInstanceOf(LineRole.Continuation.class, conventions.classifyTitle("SECTION II REPAIR (CON T)")).baseTitle());
    }

    @Test
    void stepsDrawingNotesCaptionsAndNoiseAreNotHeadings() {
        assertInstanceOf(LineRole.Body.class, conventions.classifyTitle("c. Install hardware:"));
        assertInstanceOf(LineRole.Body.class, conventions.classifyTitle("11. IDENTIFICATION WIRE MARKERS"));
        assertInstanceOf(LineRole.Body.class, conventions.classifyTitle("6 Click OK"));
        assertEquals("7-215", assertInstanceOf(LineRole.CaptionLine.class,
                conventions.classifyTitle("Table 7-215 OVHD Large Door Lower Door Wedge")).caption().number());
        assertInstanceOf(LineRole.Noise.class, conventions.classifyTitle("INTENTIONALLY LEFT BLANK"));
        assertInstanceOf(LineRole.Noise.class, conventions.classifyTitle("L"));
        assertInstanceOf(LineRole.Noise.class, conventions.classifyTitle("Page 6-272"));
        assertInstanceOf(LineRole.Heading.class, conventions.classifyTitle("Page Setup"));
    }

    @Test
    void numberPrefixMayStayOrAdvanceByOneChapter() {
        assertTrue(conventions.acceptsNumberPrefix(null, "6"));
        assertTrue(conventions.acceptsNumberPrefix("6", "6"));
        assertTrue(conventions.acceptsNumberPrefix("6", "7"));
        assertFalse(conventions.acceptsNumberPrefix("6", "10"));
        assertFalse(conventions.acceptsNumberPrefix("D", "5"));
        assertTrue(conventions.acceptsNumberPrefix("8", "A"));
    }

    @Test
    void pageLabelsNameChaptersAndAppendices() {
        assertEquals("6", conventions.chapterKeyOfPageLabel("6-11"));
        assertEquals("K", conventions.chapterKeyOfPageLabel("K-3"));
        assertNull(conventions.chapterKeyOfPageLabel("FP-3"));
        assertNull(conventions.chapterKeyOfPageLabel("iv"));
    }

    @Test
    void genericProfileTakesDecimalTitlesAndChaptersInAnyCase() {
        PatternConventions generic = TestProfiles.GENERIC;

        LineRole.Heading h = assertInstanceOf(LineRole.Heading.class, generic.classifyTitle("2.3 Wiring the Unit"));
        assertEquals("2.3", h.number());
        assertEquals(2, h.depth());
        assertEquals("Wiring the Unit", h.title());
        assertEquals("Chapter 2 Installation",
                assertInstanceOf(LineRole.Heading.class, generic.classifyTitle("Chapter 2 Installation")).title());
        assertInstanceOf(LineRole.Body.class, generic.classifyParagraph("6-4.1 Paragraphs never open sections here."));
        assertNull(generic.chapterKeyOfPageLabel("6-11"));
        assertTrue(generic.acceptsNumberPrefix("6", "10"));
    }

    @Test
    void synthesizedChapterHeadingsFollowTheProfileTemplates() {
        LineRole.Heading chapter = conventions.chapterHeading("7");
        assertEquals(SectionKind.CHAPTER, chapter.kind());
        assertEquals("CHAPTER 7", chapter.title());
        assertEquals(SectionKind.APPENDIX, conventions.chapterHeading("K").kind());
    }
}
