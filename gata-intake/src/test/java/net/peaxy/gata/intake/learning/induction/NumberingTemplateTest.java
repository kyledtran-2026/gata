package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.extraction.profile.PatternConventions;
import net.peaxy.gata.intake.extraction.profile.ProfileParser;
import net.peaxy.gata.intake.extraction.structure.LineRole;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.learning.induction.HeadingShape.Keyword;
import net.peaxy.gata.intake.learning.induction.HeadingShape.KeywordCase;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.ChapterDash;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.Decimal;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.KeywordNumber;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.LetterDash;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.Parenthesized;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every template's rule goes through the real path: the YAML tree it builds is read by
 * ProfileParser, and PatternConventions classifies lines with it, so a rule induction can produce is
 * one the pipeline accepts and reads the way the template means.
 */
class NumberingTemplateTest {

    /** A profile with one heading rule, and generic's chunking. */
    private static PatternConventions conventions(Map<String, Object> rule) {
        Map<String, Object> structure = new LinkedHashMap<>();
        structure.put("headings", List.of(rule));
        structure.put("unnumberedTitles", "BODY");
        Map<String, Object> chunking = new LinkedHashMap<>();
        chunking.put("targetTokens", 400);
        chunking.put("maxTokens", 800);
        chunking.put("overlapTokens", 0);
        chunking.put("exclude", List.of("NAVIGATION", "DECORATIVE_IMAGES"));
        chunking.put("tableInlineMaxRows", 30);
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("name", "template-test");
        profile.put("description", "one rule");
        profile.put("structure", structure);
        profile.put("chunking", chunking);
        return new PatternConventions(ProfileParser.parse(profile));
    }

    private static LineRole.Heading heading(LineRole role) {
        return assertInstanceOf(LineRole.Heading.class, role);
    }

    @Test
    void aChapterKeyword() {
        KeywordNumber t = new KeywordNumber(Keyword.CHAPTER, Set.of("N"), KeywordCase.UPPER, false);
        PatternConventions c = conventions(t.rule(false, t.defaultDepth()));

        LineRole.Heading h = heading(c.classifyTitle("CHAPTER 6 CORRECTIVE MAINTENANCE"));
        assertEquals(SectionKind.CHAPTER, h.kind());
        assertEquals(1, h.depth());
        assertEquals("6", h.number());
        assertFalse(c.classifyTitle("Chapter 6 Corrective maintenance") instanceof LineRole.Heading,
                "printed in capitals only");
        assertTrue(t.covers(HeadingShape.of("CHAPTER 6 CORRECTIVE MAINTENANCE")));
        assertFalse(t.covers(HeadingShape.of("Chapter 6 Corrective maintenance")));
    }

    @Test
    void aSectionKeywordWithRomanNumbersGluedByOcr() {
        KeywordNumber t = new KeywordNumber(Keyword.SECTION, Set.of("R"), KeywordCase.UPPER, false);
        PatternConventions c = conventions(t.rule(false, t.defaultDepth()));

        LineRole.Heading h = heading(c.classifyTitle("SECTION IIGROUP ASSEMBLY"));
        assertEquals(SectionKind.SECTION, h.kind());
        assertEquals(2, h.depth());
        assertEquals("II", h.number());
        assertArrayEquals(new int[]{1}, t.key(HeadingShape.of("SECTION I INTRODUCTION")));
        assertArrayEquals(new int[]{4}, t.key(HeadingShape.of("SECTION IV TESTS")));
    }

    @Test
    void anAppendixWithTheZeroMisreadForO() {
        KeywordNumber t = new KeywordNumber(Keyword.APPENDIX, Set.of("L"), null, true);
        PatternConventions c = conventions(t.rule(false, t.defaultDepth()));

        LineRole.Heading h = heading(c.classifyTitle("APPENDIX 0 SPECIAL TOOLS"));
        assertEquals("O", h.number(), "numberMap turns 0 into O");
        assertEquals(SectionKind.APPENDIX, heading(c.classifyTitle("Appendix B Parts")).kind(), "mixed case: any case");
        assertTrue(t.covers(HeadingShape.of("APPENDIX 0 SPECIAL TOOLS")));
        assertArrayEquals(new int[]{15}, t.key(HeadingShape.of("APPENDIX 0 SPECIAL TOOLS")));
    }

    @Test
    void decimalNumbersAsTitlesAndAsRunInParagraphs() {
        Decimal t = new Decimal(1, 3);
        PatternConventions titles = conventions(t.rule(false, 0));
        LineRole.Heading h = heading(titles.classifyTitle("2.3 Wiring"));
        assertEquals(SectionKind.NUMBERED, h.kind());
        assertEquals(2, h.depth());
        assertEquals("2.3", h.number());
        assertFalse(titles.classifyParagraph("2.3 Wiring is covered below.") instanceof LineRole.Heading);

        PatternConventions runIn = conventions(t.rule(true, 1));
        LineRole.Heading r = heading(runIn.classifyParagraph("4.2 Rent. The Tenant shall pay monthly."));
        assertEquals("4.2", r.number());
        assertEquals(3, r.depth(), "offset 1 + two parts");
        assertFalse(r.runIn().isEmpty(), "the body follows the heading");

        assertTrue(t.covers(HeadingShape.of("2.3 Wiring")));
        assertFalse(t.covers(HeadingShape.of("2.3.1.4 Too deep")));
        assertFalse(t.covers(HeadingShape.of("3 bolts are required")), "lower case after the number");
        assertFalse(new Decimal(2, 3).covers(HeadingShape.of("6 Click OK")), "single numbers left out");
    }

    @Test
    void chapterDashParagraphsAsInMilStd() {
        ChapterDash t = new ChapterDash(4);
        PatternConventions c = conventions(t.rule(true, 2));

        LineRole.Heading h = heading(c.classifyParagraph("6-4.1 General. The following procedures apply."));
        assertEquals("6-4.1", h.number());
        assertEquals(4, h.depth(), "offset 2 + two parts after the dash");
        assertEquals(3, heading(c.classifyTitle("6-1. INTRODUCTION.")).depth());
        assertArrayEquals(new int[]{6, 4, 1}, t.key(HeadingShape.of("6-4.1 General.")));
        assertTrue(t.covers(HeadingShape.of("6-1. INTRODUCTION.")));
        assertFalse(t.covers(HeadingShape.of("B-3. TITLE")));
    }

    @Test
    void letterDashParagraphsNeedAPeriodOrASubparagraph() {
        LetterDash t = new LetterDash(3);
        PatternConventions c = conventions(t.rule(true, 2));

        assertEquals("B-3", heading(c.classifyParagraph("B-3. MAINTENANCE ALLOCATION")).number());
        assertEquals("A-1.2", heading(c.classifyParagraph("A-1.2 Scope of the appendix.")).number());
        assertFalse(c.classifyParagraph("RS-485 Interface wiring follows.") instanceof LineRole.Heading);
        assertTrue(t.covers(HeadingShape.of("FP-2. FOLDOUT INDEX")));
        assertFalse(t.covers(HeadingShape.of("RS-485 Interface wiring")));
        assertArrayEquals(new int[]{2, 3}, t.key(HeadingShape.of("B-3. TITLE")));
    }

    @Test
    void parenthesizedClauses() {
        Parenthesized t = new Parenthesized(true);
        PatternConventions c = conventions(t.rule(true, 3));

        LineRole.Heading h = heading(c.classifyParagraph("(b) Payment. Rent is due on the first day."));
        assertEquals("b", h.number());
        assertEquals(3, h.depth());
        assertArrayEquals(new int[]{2}, t.key(HeadingShape.of("(b) Payment.")));
        assertFalse(t.covers(HeadingShape.of("(2) Payment.")));
    }

    @Test
    void probesCoverEveryTemplateKindOnce() {
        List<NumberingTemplate> probes = NumberingTemplate.probes();
        assertEquals(Keyword.values().length + 5, probes.size());
        for (NumberingTemplate probe : probes) {
            // Every probe's widest rule is valid too.
            conventions(probe.rule(true, probe.usesDepthOffset() ? 0 : 1));
        }
    }

    @Test
    void valuesOfNumberTokens() {
        assertEquals(7, NumberingTemplate.value("7"));
        assertEquals(2, NumberingTemplate.value("B"));
        assertEquals(4, NumberingTemplate.value("IV"));
        assertEquals(9, NumberingTemplate.value("I"), "a single I is a letter unless the shape says Roman");
        assertEquals(6 * 26 + 16, NumberingTemplate.value("FP"));
        assertNull(NumberingTemplate.value(""));
    }

    @Test
    void badParametersAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> new Decimal(0, 3));
        assertThrows(IllegalArgumentException.class, () -> new Decimal(3, 2));
        assertThrows(IllegalArgumentException.class, () -> new LetterDash(1));
        assertThrows(IllegalArgumentException.class,
                () -> new KeywordNumber(Keyword.CHAPTER, Set.of("X"), null, false));
    }
}
