package net.peaxy.gata.core.rerank;

import net.peaxy.gata.core.rerank.Reranking.Reranked;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RerankingTest {

    private static final List<String> FUSED = List.of("a", "b", "c", "d");

    private static List<String> items(List<Reranked<String>> ranked) {
        return ranked.stream().map(Reranked::item).toList();
    }

    @Test
    void theBestScoreComesFirstAndEqualScoresKeepTheirOrder() {
        List<Reranked<String>> ranked = Reranking.order(FUSED, List.of(0.2, 0.9, 0.2, 0.5), 4);

        assertEquals(List.of("b", "d", "a", "c"), items(ranked));
        assertEquals(new Reranked<>("b", 0.9, 2), ranked.getFirst());
    }

    @Test
    void candidatesBeyondTheDepthFollowUnscored() {
        List<Reranked<String>> ranked = Reranking.order(FUSED, List.of(0.2, 0.9, 1.0, 1.0), 2);

        assertEquals(List.of("b", "a", "c", "d"), items(ranked));
        assertEquals(new Reranked<>("c", null, 3), ranked.get(2));
    }

    @Test
    void aShortListIsOrderedWhole() {
        assertEquals(List.of("b", "a"), items(Reranking.order(List.of("a", "b"), List.of(0.1, 0.2), 50)));
        assertEquals(List.of(), Reranking.order(List.of(), List.of(), 50));
    }

    @Test
    void missingScoresAreAnErrorNotALastPlace() {
        assertThrows(IllegalArgumentException.class, () -> Reranking.order(FUSED, List.of(0.2), 4));
        assertThrows(IllegalArgumentException.class, () -> Reranking.order(FUSED, List.of(), 0));
    }

    @Test
    void theProbeNeedsBothScoresClearlyApart() {
        assertTrue(RerankProbe.of((q, passages) -> passages.stream().map(p -> p.contains("PX-9") ? 1.0 : 0.0).toList()).passed());
        assertFalse(new RerankProbe(0.0, 1.0).passed());
        assertFalse(new RerankProbe(0.55, 0.45).passed());
        assertFalse(new RerankProbe(0.99, 0.98).passed());
    }
}
