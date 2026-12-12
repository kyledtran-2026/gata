package local.kdt.gata.search;

import local.kdt.gata.search.ChunkSearchRepository.ChunkDetail;
import local.kdt.gata.search.ChunkSearchRepository.QuestionHit;
import local.kdt.gata.search.ChunkSearchRepository.Ranked;
import local.kdt.gata.search.SearchService.Retrieval;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** How the modes rank one retrieval, and what a hit shows of the question that found it. */
class SearchRankTest {

    private static final int K = 60;

    private static Retrieval retrieval(List<Ranked> content, List<QuestionHit> questions, List<Ranked> keyword) {
        return new Retrieval(null, List.of(), List.of(), content, questions, keyword);
    }

    private static List<Ranked> ranked(UUID... ids) {
        List<Ranked> out = new ArrayList<>();
        for (int i = 0; i < ids.length; i++) {
            out.add(new Ranked(ids[i], 0.1 * (i + 1)));
        }
        return out;
    }

    @Test
    void vectorIsContentDistanceWhenQuestionsAreNotFused() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        List<QuestionHit> questions = List.of(new QuestionHit(b, 0.05, 3, "Which bolt?"));
        for (Retrieval r : List.of(retrieval(ranked(a, b), questions, List.of()),
                retrieval(ranked(a, b), List.of(), List.of()))) {
            double weight = r.questions().isEmpty() ? 0.9 : 0;
            List<Rrf.Fused> fused = SearchService.rank(SearchMode.VECTOR, r, 10, K, weight);
            assertThat(fused).extracting(Rrf.Fused::chunkId).containsExactly(a, b);
            assertThat(fused.getFirst().score()).isEqualTo(0.1); // the distance, not a fused score
            assertThat(fused).allSatisfy(f -> assertThat(f.questionRank()).isZero());
        }
    }

    @Test
    void vectorFusesContentAndQuestions() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        List<QuestionHit> questions = List.of(new QuestionHit(b, 0.05, 2, "q"), new QuestionHit(c, 0.07, 1, "q"));
        List<Rrf.Fused> fused = SearchService.rank(SearchMode.VECTOR, retrieval(ranked(a, b), questions, List.of()),
                10, K, 0.9);
        assertThat(fused).extracting(Rrf.Fused::chunkId).containsExactly(b, a, c);
        assertThat(fused.getFirst().contentRank()).isEqualTo(2);
        assertThat(fused.getFirst().questionRank()).isEqualTo(1);
    }

    @Test
    void hybridWithWeightZeroIsContentPlusKeywords() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        List<Ranked> keyword = ranked(b);
        List<QuestionHit> questions = List.of(new QuestionHit(UUID.randomUUID(), 0.01, 1, "q"));
        List<Rrf.Fused> withQuestionsStored = SearchService.rank(SearchMode.HYBRID,
                retrieval(ranked(a, b), questions, keyword), 10, K, 0);
        List<Rrf.Fused> twoLists = Rrf.fuse(List.of(a, b), List.of(), List.of(b), Rrf.Weights.withQuestions(0), K, 10);
        assertThat(withQuestionsStored).isEqualTo(twoLists);
    }

    @Test
    void closestMergesGroupsByDistanceAndKeepsAChunkOnce() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        List<QuestionHit> rows = List.of(new QuestionHit(a, 0.30, 4, "a4"), new QuestionHit(b, 0.10, 1, "b1"),
                new QuestionHit(a, 0.20, 2, "a2"));
        List<QuestionHit> merged = SearchService.closest(rows, QuestionHit::chunkId, QuestionHit::distance, 10);
        assertThat(merged).extracting(QuestionHit::question).containsExactly("b1", "a2");
        assertThat(SearchService.closest(rows, QuestionHit::chunkId, QuestionHit::distance, 1)).hasSize(1);
    }

    @Test
    void matchedQuestionOnlyWhereTheQuestionListRankedTheHit() {
        UUID byQuestion = UUID.randomUUID();
        UUID byContent = UUID.randomUUID();
        Retrieval r = retrieval(ranked(byContent), List.of(new QuestionHit(byQuestion, 0.1, 3, "What torque?")),
                List.of());
        List<Rrf.Fused> fused = SearchService.rank(SearchMode.HYBRID, r, 10, K, 0.9);
        Map<UUID, ChunkDetail> details = new HashMap<>();
        for (UUID id : List.of(byQuestion, byContent)) {
            details.put(id, new ChunkDetail(id, UUID.randomUUID(), "m.pdf", UUID.randomUUID(), 1, "TEXT", "1", List.of("1-1"),
                    "h", "t"));
        }
        List<SearchHit> hits = SearchService.hits(fused, details, SearchService.matchedQuestions(r));
        SearchHit q = hits.stream().filter(h -> h.chunkId().equals(byQuestion)).findFirst().orElseThrow();
        SearchHit c = hits.stream().filter(h -> h.chunkId().equals(byContent)).findFirst().orElseThrow();
        assertThat(q.matchedQuestion()).isEqualTo("What torque?");
        assertThat(q.questionRank()).isEqualTo(1);
        assertThat(c.matchedQuestion()).isNull();
        // With weight 0 the same retrieval shows no question.
        List<SearchHit> off = SearchService.hits(SearchService.rank(SearchMode.HYBRID, r, 10, K, 0), details,
                SearchService.matchedQuestions(r));
        assertThat(off).allSatisfy(h -> assertThat(h.matchedQuestion()).isNull());
    }
}
