package net.peaxy.gata.intake.search;

import net.peaxy.gata.intake.search.ChunkSearchRepository.ChunkDetail;
import net.peaxy.gata.intake.search.EvaluationSet.Expect;
import net.peaxy.gata.intake.search.EvaluationSet.Question;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RelevanceTest {

    private static ChunkDetail chunk(String doc, String section, List<String> pages, String text) {
        return new ChunkDetail(UUID.randomUUID(), UUID.randomUUID(), doc, UUID.randomUUID(), 0, "TEXT", section, pages,
                "TM-1234 > " + section, text);
    }

    private static Expect expect(List<String> pages, List<String> sections, List<String> contains, List<String> docs) {
        return new Expect(pages, sections, contains, docs);
    }

    private final ChunkDetail drain = chunk("TM-1234.pdf", "Chapter 6 > 6-4.3 Drain plug", List.of("6-11", "6-12"),
            "Torque the drain plug to 35 lb-in.");

    @Test
    void anyLocatorMatchesIgnoringCase() {
        assertTrue(Relevance.relevant(drain, expect(List.of("6-12"), List.of(), List.of(), List.of())));
        assertTrue(Relevance.relevant(drain, expect(List.of(), List.of("6-4.3"), List.of(), List.of())));
        assertTrue(Relevance.relevant(drain, expect(List.of(), List.of(), List.of("35 LB-IN"), List.of())));
        assertTrue(Relevance.relevant(drain, expect(List.of("9-1"), List.of("drain PLUG"), List.of(), List.of())));
        assertFalse(Relevance.relevant(drain, expect(List.of("6-1"), List.of("6-4.4"), List.of("40 lb-in"), List.of())));
    }

    @Test
    void pagesMatchWholeLabelsNotSubstrings() {
        assertFalse(Relevance.relevant(drain, expect(List.of("6-1"), List.of(), List.of(), List.of())));
    }

    @Test
    void documentsRestrictAndAloneMeanAnyChunkOfThem() {
        assertTrue(Relevance.relevant(drain, expect(List.of("6-11"), List.of(), List.of(), List.of("tm-1234"))));
        assertFalse(Relevance.relevant(drain, expect(List.of("6-11"), List.of(), List.of(), List.of("TM-9999.pdf"))));
        assertTrue(Relevance.relevant(drain, expect(List.of(), List.of(), List.of(), List.of("TM-1234.pdf"))));
        assertFalse(Relevance.relevant(drain, expect(List.of(), List.of(), List.of(), List.of("TM-12"))));
    }

    @Test
    void firstRelevantIsOneBasedAndZeroWhenMissing() {
        ChunkDetail other = chunk("TM-1234.pdf", "Chapter 2", List.of("2-1"), "Safety");
        Expect e = expect(List.of("6-11"), List.of(), List.of(), List.of());
        assertEquals(2, Relevance.firstRelevant(List.of(other, drain, drain), e));
        assertEquals(0, Relevance.firstRelevant(List.of(other), e));
    }

    @Test
    void summarizesHitRatesAndMrr() {
        assertEquals(List.of(1, 3, 5, 10, 20), Relevance.cutoffs(20));
        assertEquals(List.of(1, 3, 5), Relevance.cutoffs(5));
        ModeSummary s = Relevance.summarize(Arrays.asList(1, 2, 7, 0), 20);
        assertEquals(4, s.questions());
        assertEquals(0.25, s.hitRate().get("@1"));
        assertEquals(0.5, s.hitRate().get("@3"));
        assertEquals(0.5, s.hitRate().get("@5"));
        assertEquals(0.75, s.hitRate().get("@10"));
        assertEquals(0.75, s.hitRate().get("@20"));
        assertEquals(Math.round((1 + 0.5 + 1.0 / 7) / 4 * 10_000) / 10_000.0, s.mrr());
        assertEquals(1, s.missed());
    }

    @Test
    void validateFillsIdsAndRejectsBadQuestions() {
        Expect e = expect(List.of("6-11"), null, null, null);
        List<Question> valid = EvaluationService.validate(new EvaluationSet(null, null, null, null, null,
                List.of(new Question(null, "Drain torque?", null, e), new Question("named", "Plug?", null, e))));
        assertEquals(List.of("q1", "named"), valid.stream().map(Question::id).toList());

        assertThrows(SearchException.Invalid.class, () -> EvaluationService.validate(
                new EvaluationSet(null, null, null, null, null, List.of())));
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.validate(
                new EvaluationSet(null, null, null, null, null, List.of(new Question("a", " ", null, e)))));
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.validate(
                new EvaluationSet(null, null, null, null, null, List.of(new Question("a", "x", null, expect(null, List.of(" "), null, null))))));
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.validate(
                new EvaluationSet(null, null, null, null, null, List.of(new Question("a", "x", null, e), new Question("a", "y", null, e)))));
    }
}