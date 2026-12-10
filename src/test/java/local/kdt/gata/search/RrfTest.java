package local.kdt.gata.search;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RrfTest {

    private static final UUID A = id(1), B = id(2), C = id(3), D = id(4);

    @Test
    void chunkInBothListsBeatsTopOfOne() {
        // A tops vectors only; B is second in both.
        List<Rrf.Fused> fused = Rrf.fuse(List.of(A, B, C), List.of(D, B), 60, 10);
        assertEquals(B, fused.getFirst().chunkId());
        assertEquals(2, fused.getFirst().vectorRank());
        assertEquals(2, fused.getFirst().keywordRank());
        assertEquals(2.0 / 62, fused.getFirst().score(), 1e-12);
    }

    @Test
    void tiesKeepVectorOrderAndAbsentRanksAreZero() {
        List<Rrf.Fused> fused = Rrf.fuse(List.of(A), List.of(D), 60, 10);
        assertEquals(List.of(A, D), fused.stream().map(Rrf.Fused::chunkId).toList());
        assertEquals(0, fused.get(0).keywordRank());
        assertEquals(0, fused.get(1).vectorRank());
    }

    @Test
    void limitsAndHandlesEmptyLists() {
        assertEquals(2, Rrf.fuse(List.of(A, B, C), List.of(), 60, 2).size());
        assertTrue(Rrf.fuse(List.of(), List.of(), 60, 5).isEmpty());
    }

    private static UUID id(int n) {
        return new UUID(0, n);
    }
}
