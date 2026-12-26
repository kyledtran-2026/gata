package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.Ranked;
import net.peaxy.gata.core.search.Rrf;
import net.peaxy.gata.core.search.SearchMode;
import net.peaxy.gata.intake.search.ChunkSearchRepository.QuestionHit;
import net.peaxy.gata.intake.search.EvaluationService.Setting;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The evaluation grid: which settings a set produces, and the question list each one ranks. */
class EvaluationGridTest {

    private static List<String> names(List<Setting> settings) {
        return settings.stream().map(Setting::name).toList();
    }

    @Test
    void gridOfThePlan() {
        List<Setting> settings = EvaluationService.settings(List.of(SearchMode.values()), List.of(0.0, 0.8, 0.9, 1.0),
                List.of(5, 10), List.of(0.0), List.of(false), List.of(false), List.of(0));
        assertEquals(List.of(
                "VECTOR w0", "VECTOR w0.8 q5", "VECTOR w0.8 q10", "VECTOR w0.9 q5", "VECTOR w0.9 q10",
                "VECTOR w1 q5", "VECTOR w1 q10",
                "KEYWORD",
                "HYBRID w0", "HYBRID w0.8 q5", "HYBRID w0.8 q10", "HYBRID w0.9 q5", "HYBRID w0.9 q10",
                "HYBRID w1 q5", "HYBRID w1 q10"), names(settings));
        Setting off = settings.getFirst();
        assertEquals(0, off.questionWeight());
        assertEquals(0, off.maxQuestions());
        Setting keyword = settings.get(7);
        assertEquals(SearchMode.KEYWORD, keyword.mode());
        assertEquals(0, keyword.maxQuestions());
    }

    @Test
    void defaultsAreTheConfiguredWeightAndEveryQuestion() {
        List<Double> weights = EvaluationService.weights(null, 0.9);
        List<Integer> counts = EvaluationService.counts(List.of());
        assertEquals(List.of(0.9), weights);
        assertEquals(List.of(SearchService.MAX_QUESTIONS), counts);
        assertEquals(List.of("HYBRID w0.9 q20"), names(EvaluationService.settings(List.of(SearchMode.HYBRID),
                weights, counts, List.of(0.0), List.of(false), List.of(false), List.of(0))));
    }

    @Test
    void duplicatesAreDroppedAndBadValuesRejected() {
        assertEquals(List.of(0.0, 0.9), EvaluationService.weights(List.of(0.0, -0.0, 0.9, 0.9), 0.9));
        assertEquals(List.of(10, 5), EvaluationService.counts(List.of(10, 5, 10)));
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.weights(List.of(1.5), 0.9));
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.weights(List.of(Double.NaN), 0.9));
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.weights(Arrays.asList(0.9, null), 0.9));
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.counts(List.of(0)));
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.counts(List.of(21)));
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.counts(List.of(1, 2, 3, 4, 5)));
    }

    @Test
    void eachSettingRanksItsOwnQuestionList() {
        UUID a = new UUID(0, 1);
        UUID b = new UUID(0, 2);
        SearchService.Retrieval base = new SearchService.Retrieval(null, List.of(), List.of(),
                List.of(new Ranked(a, 0.1)), List.of(), List.of());
        // Among its first 5 questions, b's closest is far; among all 20 it is the nearest chunk.
        SearchService.Retrievals retrievals = new SearchService.Retrievals(base, Map.of(
                5, List.of(new QuestionHit(a, 0.2, 4, "a4")),
                20, List.of(new QuestionHit(b, 0.05, 12, "b12"), new QuestionHit(a, 0.2, 4, "a4"))));
        assertEquals(List.of(), retrievals.forMax(0).questions());
        assertEquals(1, retrievals.forMax(5).questions().size());
        assertEquals("b12", retrievals.forMax(20).questions().getFirst().question());
        assertEquals(base.content(), retrievals.forMax(20).content());

        List<Rrf.Fused> five = SearchService.rank(SearchMode.VECTOR, retrievals.forMax(5), 10, 60, 0.9);
        List<Rrf.Fused> all = SearchService.rank(SearchMode.VECTOR, retrievals.forMax(20), 10, 60, 0.9);
        assertEquals(List.of(a), five.stream().map(Rrf.Fused::chunkId).toList());
        assertTrue(all.stream().anyMatch(f -> f.chunkId().equals(b) && f.questionRank() == 1));
    }
}
