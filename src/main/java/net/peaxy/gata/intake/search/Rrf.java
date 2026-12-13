package net.peaxy.gata.intake.search;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Weighted reciprocal rank fusion of up to three lists: content vectors, question vectors, and
 * keywords. Each list adds {@code weight / (k + rank)} to every chunk it ranks. Ranks, not scores,
 * are fused, because a cosine distance and a ts_rank_cd score are on unrelated scales; a chunk near
 * the top of several lists beats one at the top of only one.
 *
 * <p>Content and keyword lists weigh 1. The question list has its own weight because it is the
 * one that can promote a chunk on the strength of a generated question alone: with k = 60, a
 * question-only rank 1 at weight 0.9 scores like content rank ~8, at 0.5 like content rank ~62.
 */
final class Rrf {

    /** Weight of each list; a weight of 0 leaves the list out. */
    record Weights(double content, double question, double keyword) {

        Weights {
            if (content < 0 || question < 0 || keyword < 0) {
                throw new IllegalArgumentException("RRF weights must not be negative");
            }
        }

        /** Content and keywords at 1, questions at the given weight. */
        static Weights withQuestions(double questionWeight) {
            return new Weights(1, questionWeight, 1);
        }
    }

    /**
     * @param contentRank  1-based rank in the content vector list; 0 when absent
     * @param questionRank 1-based rank in the question vector list; 0 when absent or not fused
     * @param keywordRank  1-based rank in the keyword list; 0 when absent
     */
    record Fused(UUID chunkId, double score, int contentRank, int questionRank, int keywordRank) {
    }

    private Rrf() {
    }

    static List<Fused> fuse(List<UUID> content, List<UUID> question, List<UUID> keyword, Weights weights, int k,
                            int limit) {
        // Insertion order is content, then question, then keyword: ties keep the content list's order.
        Map<UUID, int[]> ranks = new LinkedHashMap<>();
        add(ranks, content, 0);
        if (weights.question() > 0) {
            add(ranks, question, 1);
        }
        add(ranks, keyword, 2);
        List<Fused> fused = new ArrayList<>(ranks.size());
        ranks.forEach((id, r) -> fused.add(new Fused(id,
                score(r[0], weights.content(), k) + score(r[1], weights.question(), k) + score(r[2], weights.keyword(), k),
                r[0], r[1], r[2])));
        fused.sort(Comparator.comparingDouble(Fused::score).reversed());
        return List.copyOf(fused.subList(0, Math.min(limit, fused.size())));
    }

    private static void add(Map<UUID, int[]> ranks, List<UUID> list, int slot) {
        for (int i = 0; i < list.size(); i++) {
            int[] r = ranks.computeIfAbsent(list.get(i), id -> new int[3]);
            if (r[slot] == 0) {
                r[slot] = i + 1; // a list holds a chunk once; if not, its best rank counts
            }
        }
    }

    static double score(int rank, double weight, int k) {
        return rank == 0 ? 0 : weight / (k + rank);
    }
}
