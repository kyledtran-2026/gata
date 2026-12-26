package net.peaxy.gata.core.search;

import net.peaxy.gata.core.search.Ranking.Lists;
import net.peaxy.gata.core.search.Rrf.Fused;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Ranking with the lists read a second time within the documents a query names. */
class RankingFacetTest {

    private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3), D = new UUID(0, 4);

    @Test
    void withoutAScopeOrAtWeightZeroNothingChanges() {
        Random random = new Random(7);
        for (int i = 0; i < 2000; i++) {
            Lists all = lists(random);
            Lists scoped = lists(random);
            double questions = random.nextInt(3) / 2.0;
            for (SearchMode mode : SearchMode.values()) {
                List<Fused> before = Ranking.rank(mode, all.content(), all.questions(), all.keyword(), 8, 60, questions);
                assertEquals(before, Ranking.rank(mode, all, Lists.NONE, 8, 60, questions, 1));
                assertEquals(before, Ranking.rank(mode, all, scoped, 8, 60, questions, 0));
            }
        }
    }

    @Test
    void theScopeRaisesItsChunksAndHidesNone() {
        Lists all = new Lists(ranked(A, B, C), List.of(), ranked(A, B));
        List<Fused> ranked = Ranking.rank(SearchMode.HYBRID, all, new Lists(ranked(C, D), List.of(), ranked(C)), 10, 60, 0, 1);

        assertEquals(List.of(C, A, B, D), ranked.stream().map(Fused::chunkId).toList());
        assertEquals(new Rrf.ScopedRanks(1, 0, 1), ranked.getFirst().scoped());
        assertEquals(3, ranked.getFirst().contentRank());
        assertEquals(1.0 / 63 + 1.0 / 61 + 1.0 / 61, ranked.getFirst().score(), 1e-12);
        assertEquals(0, ranked.getLast().contentRank(), "found within the scope alone");
    }

    @Test
    void aScopedListWeighsTheFacetWeightTimesItsOwn() {
        Lists scoped = new Lists(List.of(), List.of(B), List.of());
        List<Fused> ranked = Ranking.rank(SearchMode.VECTOR, new Lists(ranked(A), List.of(), List.of()), scoped, 10, 60, 0.8, 0.5);

        assertEquals(0.4 / 61, ranked.get(1).score(), 1e-12);
    }

    @Test
    void aModeUsesItsOwnScopedLists() {
        Lists all = new Lists(ranked(A), List.of(), ranked(B));
        Lists scoped = new Lists(ranked(C), List.of(), ranked(D));

        assertEquals(List.of(A, C), Ranking.rank(SearchMode.VECTOR, all, scoped, 9, 60, 0, 1).stream().map(Fused::chunkId).toList());
        assertEquals(List.of(B, D), Ranking.rank(SearchMode.KEYWORD, all, scoped, 9, 60, 0, 1).stream().map(Fused::chunkId).toList());
        assertTrue(Ranking.rank(SearchMode.HYBRID, all, scoped, 9, 60, 0, 1).size() == 4);
    }

    private static Lists lists(Random random) {
        return new Lists(ranked(some(random)), List.of(some(random)), ranked(some(random)));
    }

    private static UUID[] some(Random random) {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            ids.add(new UUID(1, i));
        }
        Collections.shuffle(ids, random);
        return ids.subList(0, random.nextInt(12)).toArray(UUID[]::new);
    }

    private static List<Ranked> ranked(UUID... ids) {
        List<Ranked> list = new ArrayList<>();
        for (UUID id : ids) {
            list.add(new Ranked(id, 0.1 * (list.size() + 1)));
        }
        return list;
    }
}
