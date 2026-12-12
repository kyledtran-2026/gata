package local.kdt.gata.search;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** Weighted fusion, with the equivalences the design's weight table states. */
class RrfTest {

    private static final int K = 60;

    /** The content rank whose score equals a question-only rank 1 at this weight. */
    private static double equivalentContentRank(double weight) {
        return (K + 1) / weight - K;
    }

    @Test
    void weightTableOfTheDesign() {
        assertThat(equivalentContentRank(1.0)).isCloseTo(1, within(0.01));
        assertThat(equivalentContentRank(0.9)).isCloseTo(7.8, within(0.1));
        assertThat(equivalentContentRank(0.8)).isCloseTo(16.25, within(0.1));
        assertThat(equivalentContentRank(0.5)).isCloseTo(62, within(0.01));
    }

    @Test
    void questionOnlyChunkPlacesWhereItsWeightSays() {
        List<UUID> content = ids(20);
        UUID onlyByQuestion = UUID.randomUUID();
        // At 0.9 a question-only rank 1 (0.9/61 = 0.014754) falls between content ranks 7 (0.014925) and 8 (0.014706).
        List<Rrf.Fused> fused = Rrf.fuse(content, List.of(onlyByQuestion), List.of(), Rrf.Weights.withQuestions(0.9),
                K, 20);
        assertThat(fused.get(7).chunkId()).isEqualTo(onlyByQuestion);
        assertThat(fused.get(7).contentRank()).isZero();
        assertThat(fused.get(7).questionRank()).isEqualTo(1);
        // At 0.5 it falls below all twenty content hits.
        fused = Rrf.fuse(content, List.of(onlyByQuestion), List.of(), Rrf.Weights.withQuestions(0.5), K, 21);
        assertThat(fused.getLast().chunkId()).isEqualTo(onlyByQuestion);
    }

    @Test
    void agreementBeatsOneList() {
        List<UUID> content = ids(5);
        // Content rank 3 that is also question rank 2 overtakes content rank 1 found only by content.
        List<Rrf.Fused> fused = Rrf.fuse(content, List.of(UUID.randomUUID(), content.get(2)), List.of(),
                Rrf.Weights.withQuestions(0.9), K, 5);
        assertThat(fused.getFirst().chunkId()).isEqualTo(content.get(2));
        assertThat(fused.getFirst().score()).isCloseTo(1.0 / 63 + 0.9 / 62, within(1e-12));
    }

    @Test
    void weightZeroLeavesTheQuestionListOut() {
        List<UUID> content = ids(3);
        List<UUID> keyword = List.of(content.get(2), content.get(0));
        List<Rrf.Fused> without = Rrf.fuse(content, List.of(), keyword, Rrf.Weights.withQuestions(0), K, 10);
        List<Rrf.Fused> ignored = Rrf.fuse(content, List.of(UUID.randomUUID(), content.get(1)), keyword,
                Rrf.Weights.withQuestions(0), K, 10);
        assertThat(ignored).isEqualTo(without);
        assertThat(ignored).allSatisfy(f -> assertThat(f.questionRank()).isZero());
    }

    @Test
    void threeListsAndTiesKeepContentOrder() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        List<Rrf.Fused> fused = Rrf.fuse(List.of(a, b), List.of(c), List.of(c, a), new Rrf.Weights(1, 1, 1), K, 10);
        // c: question 1 + keyword 1 = 2/61; a: content 1 + keyword 2 = 1/61 + 1/62; b: content 2 = 1/62.
        assertThat(fused).extracting(Rrf.Fused::chunkId).containsExactly(c, a, b);
        assertThat(fused.getFirst().questionRank()).isEqualTo(1);
        assertThat(fused.getFirst().keywordRank()).isEqualTo(1);
        // Equal scores: the content list's order decides.
        fused = Rrf.fuse(List.of(a, b), List.of(), List.of(b, a), new Rrf.Weights(1, 0, 1), K, 10);
        assertThat(fused).extracting(Rrf.Fused::chunkId).containsExactly(a, b);
    }

    private static List<UUID> ids(int n) {
        return java.util.stream.Stream.generate(UUID::randomUUID).limit(n).toList();
    }
}
