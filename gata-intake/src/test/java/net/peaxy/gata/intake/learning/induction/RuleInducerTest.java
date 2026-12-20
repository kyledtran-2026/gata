package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.learning.induction.HeadingShape.Keyword;
import net.peaxy.gata.intake.learning.induction.HeadingShape.KeywordCase;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.ChapterDash;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.Decimal;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.KeywordNumber;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.LetterDash;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.Parenthesized;
import net.peaxy.gata.intake.learning.induction.RuleInducer.Induction;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static net.peaxy.gata.intake.learning.induction.InductionFixtures.candidates;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleInducerTest {

    private static List<NumberingTemplate> templates(Induction induction) {
        return induction.rules().stream().map(RuleOption::template).toList();
    }

    @Test
    void aChapterDashManualWithSectionsAndALetteredAppendix() {
        Induction induction = RuleInducer.induce(InductionFixtures.chapterDashManual(), 0.02, 0);

        assertEquals(List.of(
                new KeywordNumber(Keyword.CHAPTER, Set.of("N"), KeywordCase.UPPER, false),
                new KeywordNumber(Keyword.APPENDIX, Set.of("L"), KeywordCase.UPPER, false),
                new KeywordNumber(Keyword.SECTION, Set.of("R"), KeywordCase.UPPER, false),
                new ChapterDash(2),
                new LetterDash(2)), templates(induction));
        RuleOption paragraphs = induction.rules().get(3);
        assertTrue(paragraphs.paragraphs(), "every chapter-dash heading is a paragraph");
        assertEquals(List.of(2, 1), paragraphs.depths(), "one level below SECTION");
        assertEquals(1.0, paragraphs.sequenceShare(), 1e-9);
        assertEquals(List.of("1-1. SCOPE. This manual covers the pump.", "1-2. PURPOSE. It describes operation.",
                "1-2.1 Detail. Read the warnings first."), paragraphs.examples());
        assertFalse(induction.rules().getFirst().paragraphs(), "chapters are title blocks");
        assertTrue(induction.offerPrefixSequence());
        assertEquals(17, induction.candidates());
        assertEquals(13, induction.shaped());
    }

    @Test
    void aDecimalManualWhoseSingleNumbersAreHeadings() {
        Induction induction = RuleInducer.induce(InductionFixtures.decimalManual(), 0.02, 0);

        assertEquals(List.of(new Decimal(1, 2)), templates(induction));
        assertEquals(List.of(0, 1), induction.rules().getFirst().depths());
        assertFalse(induction.rules().getFirst().paragraphs());
        assertNull(induction.bodyTitles(), "single numbers are headings here");
        assertFalse(induction.offerPrefixSequence());
    }

    @Test
    void stepsOfABoundInManualBecomeBodyTitles() {
        Induction induction = RuleInducer.induce(candidates("T 6 Click OK", "T 1 Select the port", "T 6 Click OK",
                "T 2 Enter the name", "T 1.1 Setup", "T 1.2 Login", "T 2.1 Usage", "T 2.2 Logout"), 0.02, 0);

        assertEquals(List.of(new Decimal(2, 2)), templates(induction), "only numbers of two parts are headings");
        assertNotNull(induction.bodyTitles());
        assertEquals(RuleInducer.BARE_NUMBER_TITLE, induction.bodyTitles().pattern());
        assertEquals(4, induction.bodyTitles().matches());
        assertEquals(1.0 / 3, induction.bodyTitles().sequenceShare(), 1e-9, "only 1 after 6, a restart, counts");
    }

    @Test
    void parenthesizedClausesOfALegalText() {
        Induction induction = RuleInducer.induce(candidates("T Article 1 Term", "P (a) Start. The lease begins in May.",
                "P (b) End. It ends after a year.", "T Article 2 Rent", "P (a) Payment. Rent is due monthly.",
                "P (b) Late fees. A fee applies.", "P (c) Deposit. One month is held."), 0.02, 0);

        assertEquals(List.of(new KeywordNumber(Keyword.ARTICLE, Set.of("N"), KeywordCase.TITLE, false),
                new Parenthesized(true)), templates(induction));
        RuleOption clauses = induction.rules().get(1);
        assertTrue(clauses.paragraphs());
        assertEquals(List.of(3, 2, 4), clauses.depths());
        assertEquals(1.0, clauses.sequenceShare(), 1e-9, "a, b; a, b, c: the letters restart under each article");
    }

    @Test
    void anAppendixZeroIsTheLetterO() {
        Induction induction = RuleInducer.induce(candidates("T APPENDIX A TOOLS", "T APPENDIX B PARTS",
                "T APPENDIX 0 SPECIAL"), 0.02, 0);

        assertEquals(List.of(new KeywordNumber(Keyword.APPENDIX, Set.of("L"), KeywordCase.UPPER, true)),
                templates(induction));
    }

    @Test
    void mixedCaseKeywordsIgnoreCase() {
        Induction induction = RuleInducer.induce(candidates("T CHAPTER 1 SCOPE", "T Chapter 2 Wiring"), 0.02, 0);

        assertNull(((KeywordNumber) templates(induction).getFirst()).printed());
    }

    @Test
    void schemesWithoutSupportOrThatDoNotCountUpAreDroppedWithTheReason() {
        Induction sparse = RuleInducer.induce(InductionFixtures.decimalManual(), 0.9, 0);
        assertTrue(sparse.rules().isEmpty());
        assertTrue(sparse.dropped().getFirst().reason().startsWith("covers 85.7% of the candidates, below the 90.0% required"),
                sparse.dropped().getFirst().reason());

        Induction jumping = RuleInducer.induce(candidates("P 3-7. ALPHA. x", "P 1-2. BETA. x", "P 5-1. GAMMA. x",
                "P 2-9. DELTA. x"), 0.02, 0);
        assertTrue(jumping.rules().isEmpty());
        assertEquals("paragraph", jumping.dropped().getFirst().template());
        assertTrue(jumping.dropped().getFirst().reason().startsWith("0% of its numbers count up"));
    }

    @Test
    void pageLabelsWhenMostSamplesHaveThem() {
        Induction with = RuleInducer.induce(InductionFixtures.chapterDashManual(), 0.02, 0.8);
        assertNotNull(with.pageLabels());
        assertEquals(RuleInducer.CHAPTER_KEY, with.pageLabels().chapterKey());
        assertEquals("CHAPTER {key}", with.pageLabels().chapterHeading());
        assertEquals("APPENDIX {key}", with.pageLabels().appendixHeading());

        Induction titleCase = RuleInducer.induce(candidates("T Chapter 1 Scope", "T Chapter 2 Wiring"), 0.02, 0.8);
        assertEquals("Chapter {key}", titleCase.pageLabels().chapterHeading());

        assertNull(RuleInducer.induce(InductionFixtures.chapterDashManual(), 0.02, 0.3).pageLabels());
    }

    @Test
    void examplesAreOneShortLine() {
        List<String> examples = RuleInducer.examples(candidates("P 6-4.1 General.\nThe following " + "x".repeat(100)));

        assertEquals(1, examples.size());
        assertFalse(examples.getFirst().contains("\n"));
        assertEquals(RuleInducer.EXAMPLE_CHARS + 1, examples.getFirst().length(), "cut, with an ellipsis");
    }
}
