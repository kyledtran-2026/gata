package net.peaxy.gata.intake.search;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Weighted fusion of content, question and keyword lists, with the equivalences the design's weight table states. */
class RrfTest {

    private static final int K = 60;
    private static final UUID A = id(1), B = id(2), C = id(3), D = id(4);

    /** Content and keywords only, as HYBRID fuses them at question weight 0. */
    private static List<Rrf.Fused> twoLists(List<UUID> content, List<UUID> keyword, int limit) {
        return Rrf.fuse(content, List.of(), keyword, Rrf.Weights.withQuestions(0), K, limit);
    }

    @Test
    void chunkInBothListsBeatsTopOfOne() {
        // A tops content only; B is second in both.
        List<Rrf.Fused> fused = twoLists(List.of(A, B, C), List.of(D, B), 10);
        assertEquals(B, fused.getFirst().chunkId());
        assertEquals(2, fused.getFirst().contentRank());
        assertEquals(2, fused.getFirst().keywordRank());
        assertEquals(0, fused.getFirst().questionRank());
        assertEquals(2.0 / 62, fused.getFirst().score(), 1e-12);
    }

    @Test
    void tiesKeepContentOrderAndAbsentRanksAreZero() {
        List<Rrf.Fused> fused = twoLists(List.of(A), List.of(D), 10);
        assertEquals(List.of(A, D), chunkIds(fused));
        assertEquals(0, fused.get(0).keywordRank());
        assertEquals(0, fused.get(1).contentRank());
    }

    @Test
    void limitsAndHandlesEmptyLists() {
        assertEquals(2, twoLists(List.of(A, B, C), List.of(), 2).size());
        assertTrue(twoLists(List.of(), List.of(), 5).isEmpty());
        assertTrue(Rrf.fuse(List.of(), List.of(), List.of(), Rrf.Weights.withQuestions(0.9), K, 5).isEmpty());
    }

    @Test
    void weightTableOfTheDesign() {
        assertEquals(1, equivalentContentRank(1.0), 0.01);
        assertEquals(7.8, equivalentContentRank(0.9), 0.1);
        assertEquals(16.25, equivalentContentRank(0.8), 0.01);
        assertEquals(62, equivalentContentRank(0.5), 0.01);
    }

    @Test
    void questionOnlyChunkPlacesWhereItsWeightSays() {
        List<UUID> content = ids(100, 20);
        // At 0.9 a question-only rank 1 (0.9/61 = 0.014754) falls between content ranks 7 (1/67) and 8 (1/68).
        List<Rrf.Fused> fused = Rrf.fuse(content, List.of(D), List.of(), Rrf.Weights.withQuestions(0.9), K, 20);
        assertEquals(D, fused.get(7).chunkId());
        assertEquals(0, fused.get(7).contentRank());
        assertEquals(1, fused.get(7).questionRank());
        // At 0.5 it falls below all twenty content hits.
        fused = Rrf.fuse(content, List.of(D), List.of(), Rrf.Weights.withQuestions(0.5), K, 21);
        assertEquals(D, fused.getLast().chunkId());
    }

    @Test
    void agreementBeatsOneList() {
        // C is content rank 3 and question rank 2, so it overtakes A, which is content rank 1 alone.
        List<Rrf.Fused> fused = Rrf.fuse(List.of(A, B, C), List.of(D, C), List.of(), Rrf.Weights.withQuestions(0.9),
                K, 5);
        assertEquals(C, fused.getFirst().chunkId());
        assertEquals(1.0 / 63 + 0.9 / 62, fused.getFirst().score(), 1e-12);
    }

    @Test
    void weightZeroLeavesTheQuestionListOut() {
        List<UUID> content = List.of(A, B, C);
        List<UUID> keyword = List.of(C, A);
        List<Rrf.Fused> ignored = Rrf.fuse(content, List.of(D, B), keyword, Rrf.Weights.withQuestions(0), K, 10);
        assertEquals(twoLists(content, keyword, 10), ignored);
        assertTrue(ignored.stream().allMatch(f -> f.questionRank() == 0));
    }

    @Test
    void threeListsFused() {
        // C: question 1 + keyword 1 = 2/61; A: content 1 + keyword 2 = 1/61 + 1/62; B: content 2 = 1/62.
        List<Rrf.Fused> fused = Rrf.fuse(List.of(A, B), List.of(C), List.of(C, A), new Rrf.Weights(1, 1, 1), K, 10);
        assertEquals(List.of(C, A, B), chunkIds(fused));
        assertEquals(1, fused.getFirst().questionRank());
        assertEquals(1, fused.getFirst().keywordRank());
        assertEquals(2.0 / 61, fused.getFirst().score(), 1e-12);
    }

    /** The content rank whose score equals a question-only rank 1 at this weight. */
    private static double equivalentContentRank(double weight) {
        return (K + 1) / weight - K;
    }

    private static List<UUID> chunkIds(List<Rrf.Fused> fused) {
        return fused.stream().map(Rrf.Fused::chunkId).toList();
    }

    private static List<UUID> ids(int from, int n) {
        return IntStream.range(from, from + n).mapToObj(RrfTest::id).toList();
    }

    private static UUID id(int n) {
        return new UUID(0, n);
    }
}
