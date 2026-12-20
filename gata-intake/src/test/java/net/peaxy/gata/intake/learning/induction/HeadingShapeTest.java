package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.learning.induction.HeadingShape.Follow;
import net.peaxy.gata.intake.learning.induction.HeadingShape.Keyword;
import net.peaxy.gata.intake.learning.induction.HeadingShape.KeywordCase;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class HeadingShapeTest {

    private static HeadingShape shape(String text) {
        HeadingShape s = HeadingShape.of(text);
        assertNotNull(s, text);
        return s;
    }

    @Test
    void chapterDashParagraphs() {
        HeadingShape s = shape("6-4.1 General. The following procedures apply.");
        assertEquals("N-N.N", s.code());
        assertEquals("6-4.1", s.number());
        assertEquals(List.of("6", "4", "1"), s.parts());
        assertEquals(Follow.UPPER, s.follow());
        assertEquals("General. The following procedures apply.", s.rest());

        assertEquals("N-N.", shape("6-1. INTRODUCTION.").code());
        assertEquals("6-1", shape("6-1. INTRODUCTION.").number());
    }

    @Test
    void letterDashParagraphs() {
        assertEquals("L-N.", shape("B-3. TITLE").code());
        assertEquals("FP-2", shape("FP-2. FOLDOUT INDEX").number());
        assertEquals("L-N.N", shape("A-1.2 Scope").code());
        assertEquals("L-N", shape("RS-485 interface wiring").code(), "a part number, not a paragraph");
    }

    @Test
    void decimalNumbers() {
        assertEquals("N.N", shape("2.3 Wiring").code());
        assertEquals("N.N.", shape("4.2. Tools").code());
        assertEquals("N.", shape("1. SCOPE").code());
        assertEquals("N", shape("12 Click OK").code());
        assertEquals(Follow.LOWER, shape("3 bolts are required").follow());
    }

    @Test
    void keywordsWithTheirCaseAndNumber() {
        HeadingShape chapter = shape("CHAPTER 6 CORRECTIVE MAINTENANCE");
        assertEquals(Keyword.CHAPTER, chapter.keyword());
        assertEquals(KeywordCase.UPPER, chapter.keywordCase());
        assertEquals("N", chapter.code());
        assertEquals("CORRECTIVE MAINTENANCE", chapter.rest());

        assertEquals(KeywordCase.TITLE, shape("Chapter 2 Installation").keywordCase());
        assertEquals(KeywordCase.LOWER, shape("appendix 3 tables").keywordCase());
        assertNull(HeadingShape.of("appendix c tables"), "keyword numbers are digits, capitals or Roman numerals");
        assertEquals("L", shape("APPENDIX B ILLUSTRATED PARTS").code());
        assertEquals("N", shape("ARTICLE 4. TERM").code());
        assertEquals(Follow.NONE, shape("APPENDIX K").follow());
    }

    @Test
    void romanNumeralsAgainstSingleCapitals() {
        assertEquals("R", shape("SECTION II GROUP ASSEMBLY").code());
        assertEquals("R", shape("SECTION I INTRODUCTION").code(), "a single I after SECTION is Roman");
        assertEquals("L", shape("APPENDIX I INDEX").code(), "after APPENDIX it is the letter I");
        assertEquals("R.", shape("IV. Results").code(), "a period after the number is kept, as in N.");
    }

    @Test
    void ocrGlueAfterARomanNumeral() {
        HeadingShape s = shape("SECTION IIGROUP ASSEMBLY PARTS LIST");
        assertEquals("R", s.code());
        assertEquals("II", s.number());
        assertEquals("GROUP ASSEMBLY PARTS LIST", s.rest());
    }

    @Test
    void parenthesizedClauses() {
        assertEquals("(l)", shape("(a) Remove the cover.").code());
        assertEquals("a", shape("(a) Remove the cover.").number());
        assertEquals("(N)", shape("(12) Torque values").code());
    }

    @Test
    void textThatIsNotNumberedHasNoShape() {
        assertNull(HeadingShape.of("General Information"));
        assertNull(HeadingShape.of("Chapter overview"), "a keyword without a number");
        assertNull(HeadingShape.of("Figure 6-1. Panel layout"));
        assertNull(HeadingShape.of("1990 Edition"), "four digits are a year");
        assertNull(HeadingShape.of("SECTIONAL VIEW"));
        assertNull(HeadingShape.of("PART NUMBER LIST"), "a keyword followed by a word");
    }
}
