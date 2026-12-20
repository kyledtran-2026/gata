package net.peaxy.gata.intake.learning.llm;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import net.peaxy.gata.intake.learning.induction.HeadingCandidate;
import net.peaxy.gata.intake.learning.induction.HeadingShape;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeadingSamplesTest {

    private static final UUID DOC = UUID.nameUUIDFromBytes("brakes".getBytes());

    private static HeadingCandidate title(String text, int page) {
        return new HeadingCandidate(DOC, text, ExtractionProfile.Source.TITLE, page, HeadingShape.of(text));
    }

    private static HeadingCandidate paragraph(String text, int page) {
        return new HeadingCandidate(DOC, text, ExtractionProfile.Source.PARAGRAPH, page, HeadingShape.of(text));
    }

    /** One chapter, an appendix, two unnumbered titles, and twenty run-in paragraphs. */
    private static List<HeadingCandidate> manual() {
        List<HeadingCandidate> c = new ArrayList<>();
        c.add(title("CHAPTER 3 BRAKES", 0));
        c.add(title("Safety Precautions", 0));
        for (int i = 1; i <= 20; i++) {
            c.add(paragraph("3-" + i + ". STEP " + i + ". Check the air dryer.", i));
        }
        c.add(title("Torque Values", 21));
        c.add(title("APPENDIX B WIRING", 22));
        return c;
    }

    @Test
    void shapesNameTheKeywordInItsCaseAndTheNumberCode() {
        assertEquals("CHAPTER N", HeadingSamples.shapeOf(title("CHAPTER 3 BRAKES", 0)));
        assertEquals("Chapter N", HeadingSamples.shapeOf(title("Chapter 3 Brakes", 0)));
        assertEquals("N-N.", HeadingSamples.shapeOf(paragraph("3-4. STEP. Check.", 0)));
        assertEquals(HeadingSamples.UNNUMBERED, HeadingSamples.shapeOf(title("Torque Values", 0)));
    }

    @Test
    void shapesAreCountedMostCommonFirstWithExamples() {
        List<HeadingSamples.Shape> shapes = HeadingSamples.shapes(manual());

        assertEquals(List.of("N-N.", HeadingSamples.UNNUMBERED, "CHAPTER N", "APPENDIX L"),
                shapes.stream().map(HeadingSamples.Shape::shape).toList());
        assertEquals(20, shapes.getFirst().paragraphs());
        assertEquals(0, shapes.getFirst().titles());
        assertEquals(HeadingSamples.SHAPE_EXAMPLES, shapes.getFirst().examples().size());
        assertEquals(List.of("Safety Precautions", "Torque Values"), shapes.get(1).examples());
    }

    @Test
    void theSampleGivesEveryShapeItsShareAndKeepsDocumentOrder() {
        List<HeadingSamples.Sample> s = HeadingSamples.sample(manual(), Map.of(DOC, "brakes.pdf"), c -> false, 8);

        assertEquals(8, s.size());
        // chapter, appendix and both unnumbered titles are all in; the paragraphs fill the rest
        assertTrue(s.stream().anyMatch(x -> x.text().equals("CHAPTER 3 BRAKES")));
        assertTrue(s.stream().anyMatch(x -> x.text().equals("APPENDIX B WIRING")));
        assertEquals(2, s.stream().filter(x -> x.shape().equals(HeadingSamples.UNNUMBERED)).count());
        assertEquals(4, s.stream().filter(x -> x.shape().equals("N-N.")).count());
        List<Integer> pages = s.stream().map(HeadingSamples.Sample::page).toList();
        assertEquals(pages.stream().sorted().toList(), pages, "document order");
        assertEquals("brakes.pdf", s.getFirst().document());
        assertEquals(1, s.getFirst().page(), "pages are 1-based");
    }

    @Test
    void paragraphsArePickedThroughoutTheirShape() {
        List<HeadingSamples.Sample> s = HeadingSamples.sample(manual(), Map.of(), c -> false, 8);

        List<String> paragraphs = s.stream().filter(x -> x.shape().equals("N-N.")).map(HeadingSamples.Sample::text).toList();
        assertEquals("3-1. STEP 1. Check the air dryer.", paragraphs.getFirst());
        assertEquals("3-16. STEP 16. Check the air dryer.", paragraphs.getLast(), "spaced, not the first four");
    }

    @Test
    void foundIsAskedPerSample() {
        List<HeadingSamples.Sample> s = HeadingSamples.sample(manual(), Map.of(),
                c -> c.text().startsWith("CHAPTER"), 100);

        assertEquals(24, s.size(), "fewer candidates than the limit: all of them");
        assertTrue(s.getFirst().found());
        assertTrue(s.stream().skip(1).noneMatch(HeadingSamples.Sample::found));
    }

    @Test
    void quotasShareTheLimitAndPassOnWhatASmallShapeCannotUse() {
        Map<String, List<Integer>> byShape = new LinkedHashMap<>();
        byShape.put("a", List.of(0));
        byShape.put("b", List.of(1, 2, 3, 4, 5, 6));
        byShape.put("c", List.of(7, 8, 9, 10));

        assertEquals(Map.of("a", 1, "b", 3, "c", 3), HeadingSamples.quotas(byShape, 7));
        assertEquals(Map.of("a", 1, "b", 1, "c", 0), HeadingSamples.quotas(byShape, 2), "in shape order");
        assertEquals(List.of(1, 3, 5), HeadingSamples.spaced(List.of(1, 2, 3, 4, 5, 6), 3));
        assertTrue(HeadingSamples.sample(manual(), Map.of(), c -> true, 0).isEmpty());
    }
}
