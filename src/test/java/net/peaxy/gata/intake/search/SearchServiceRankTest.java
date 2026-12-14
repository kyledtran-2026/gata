package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.Ranked;
import net.peaxy.gata.core.search.Rrf;
import net.peaxy.gata.core.search.SearchMode;
import net.peaxy.gata.intake.search.ChunkSearchRepository.ChunkDetail;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SearchServiceRankTest {

    private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3);
    private static final int RRF_K = 60;
    /** The default weight; with no question hits in the retrieval it must not change any ranking. */
    private static final double QUESTION_WEIGHT = 0.9;

    /** Content and keyword lists only: a project without questions. */
    private final SearchService.Retrieval retrieval = new SearchService.Retrieval(null, List.of(), List.of(),
            List.of(new Ranked(A, 0.10), new Ranked(B, 0.20)), List.of(),
            List.of(new Ranked(C, 2.5), new Ranked(B, 0.4)));

    @Test
    void singleModesKeepTheirOwnScoresAndRanks() {
        List<Rrf.Fused> vector = SearchService.rank(SearchMode.VECTOR, retrieval, 1, RRF_K, QUESTION_WEIGHT);
        assertEquals(List.of(new Rrf.Fused(A, 0.10, 1, 0, 0)), vector);
        List<Rrf.Fused> keyword = SearchService.rank(SearchMode.KEYWORD, retrieval, 5, RRF_K, QUESTION_WEIGHT);
        assertEquals(List.of(new Rrf.Fused(C, 2.5, 0, 0, 1), new Rrf.Fused(B, 0.4, 0, 0, 2)), keyword);
    }

    @Test
    void hybridFusesBoth() {
        // B: content 2 + keyword 2 = 2/62 beats A: content 1 = 1/61 and C: keyword 1 = 1/61.
        List<Rrf.Fused> fused = SearchService.rank(SearchMode.HYBRID, retrieval, 3, RRF_K, QUESTION_WEIGHT);
        assertEquals(B, fused.getFirst().chunkId());
        assertEquals(2, fused.getFirst().contentRank());
        assertEquals(0, fused.getFirst().questionRank());
        assertEquals(2, fused.getFirst().keywordRank());
    }

    @Test
    void hitsSkipChunksThatDisappearedAndRenumber() {
        ChunkDetail b = new ChunkDetail(B, new UUID(1, 1), "TM.pdf", new UUID(2, 2), 4, "TEXT", "6-4", List.of("6-11"),
                "h", "t");
        List<SearchHit> hits = SearchService.hits(
                SearchService.rank(SearchMode.VECTOR, retrieval, 2, RRF_K, QUESTION_WEIGHT), Map.of(B, b), Map.of());
        assertEquals(1, hits.size());
        assertEquals(1, hits.getFirst().rank());
        assertEquals(2, hits.getFirst().contentRank());
        assertEquals("TM.pdf", hits.getFirst().document());
        assertNull(hits.getFirst().matchedQuestion());
    }
}
