package local.kdt.gata.search;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Reciprocal rank fusion: each list adds 1 / (k + rank) to every chunk it ranks. Ranks, not scores,
 * are fused, because a cosine distance and a ts_rank_cd score are on unrelated scales; a chunk near
 * the top of both lists beats one at the top of only one.
 */
final class Rrf {

    /**
     * @param vectorRank  1-based rank in the vector list; 0 when absent
     * @param keywordRank 1-based rank in the keyword list; 0 when absent
     */
    record Fused(UUID chunkId, double score, int vectorRank, int keywordRank) {
    }

    private Rrf() {
    }

    static List<Fused> fuse(List<UUID> vector, List<UUID> keyword, int k, int limit) {
        Map<UUID, int[]> ranks = new LinkedHashMap<>();
        for (int i = 0; i < vector.size(); i++) {
            ranks.computeIfAbsent(vector.get(i), id -> new int[2])[0] = i + 1;
        }
        for (int i = 0; i < keyword.size(); i++) {
            ranks.computeIfAbsent(keyword.get(i), id -> new int[2])[1] = i + 1;
        }
        List<Fused> fused = new ArrayList<>(ranks.size());
        ranks.forEach((id, r) -> fused.add(new Fused(id, score(r[0], k) + score(r[1], k), r[0], r[1])));
        // Ties keep the vector list's order (LinkedHashMap insertion order, stable sort).
        fused.sort(Comparator.comparingDouble(Fused::score).reversed());
        return fused.subList(0, Math.min(limit, fused.size()));
    }

    private static double score(int rank, int k) {
        return rank == 0 ? 0 : 1.0 / (k + rank);
    }
}
