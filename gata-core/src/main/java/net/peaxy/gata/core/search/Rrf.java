package net.peaxy.gata.core.search;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Weighted reciprocal rank fusion of ranked lists: content vectors, question vectors, and keywords,
 * and the same three within the documents a query names ({@link Ranking.Lists}). Each list adds {@code weight / (k + rank)} to every chunk it ranks. Ranks, not scores,
 * are fused, because a cosine distance and a ts_rank_cd score are on unrelated scales; a chunk near
 * the top of several lists beats one at the top of only one.
 *
 * <p>Content and keyword lists weigh 1. The question list has its own weight because it is the
 * one that can promote a chunk on the strength of a generated question alone: with k = 60, a
 * question-only rank 1 at weight 0.9 scores like content rank ~8, at 0.5 like content rank ~62.
 *
 * <p>GATA-IN's evaluation scores are only meaningful if GATA-CHAT fuses the same way, so both use
 * this class.
 */
public final class Rrf {

    /** Weight of each list; a weight of 0 leaves the list out. */
    public record Weights(double content, double question, double keyword) {

        public Weights {
            if (content < 0 || question < 0 || keyword < 0) {
                throw new IllegalArgumentException("RRF weights must not be negative");
            }
        }

        /** Content and keywords at 1, questions at the given weight. */
        public static Weights withQuestions(double questionWeight) {
            return new Weights(1, questionWeight, 1);
        }
    }

    /**
     * One ranked chunk.
     *
     * @param score        the fused score, or a single list's own score where a mode does not fuse
     *                     (see {@link Ranking#rank})
     * @param contentRank  1-based rank in the content vector list; 0 when absent
     * @param questionRank 1-based rank in the question vector list; 0 when absent or not fused
     * @param keywordRank  1-based rank in the keyword list; 0 when absent
     * @param scoped       its ranks in the lists read within the documents the query names
     */
    public record Fused(UUID chunkId, double score, int contentRank, int questionRank, int keywordRank,
                        ScopedRanks scoped) {

        /** A chunk of a search without a facet scope. */
        public Fused(UUID chunkId, double score, int contentRank, int questionRank, int keywordRank) {
            this(chunkId, score, contentRank, questionRank, keywordRank, ScopedRanks.NONE);
        }
    }

    /** 1-based ranks in the lists read within a facet scope; 0 when absent, or when there was no scope. */
    public record ScopedRanks(int content, int question, int keyword) {

        public static final ScopedRanks NONE = new ScopedRanks(0, 0, 0);
    }

    /** A list to fuse, best first. */
    public record RankList(List<UUID> chunkIds, double weight) {

        public RankList {
            if (!(weight >= 0)) {
                throw new IllegalArgumentException("RRF weights must not be negative");
            }
        }
    }

    /** A chunk of any number of lists, with its rank in each: 1-based, 0 when absent. */
    public record Merged(UUID chunkId, double score, List<Integer> ranks) {
    }

    private Rrf() {
    }

    /**
     * Fuses the lists, best first, at most {@code limit} chunks. Ties keep the content list's
     * order, then the question list's, then the keyword list's.
     *
     * @param k the RRF constant (60 in GATA); larger values flatten the difference between ranks
     */
    public static List<Fused> fuse(List<UUID> content, List<UUID> question, List<UUID> keyword, Weights weights,
                                   int k, int limit) {
        return fuse(List.of(new RankList(content, weights.content()),
                new RankList(weights.question() > 0 ? question : List.of(), weights.question()),
                new RankList(keyword, weights.keyword())), k, limit).stream()
                .map(m -> new Fused(m.chunkId(), m.score(), m.ranks().get(0), m.ranks().get(1), m.ranks().get(2)))
                .toList();
    }

    /**
     * Fuses any number of lists, best first, at most {@code limit} chunks. Ties keep the order of the
     * lists, then the order within a list.
     */
    public static List<Merged> fuse(List<RankList> lists, int k, int limit) {
        Map<UUID, int[]> ranks = new LinkedHashMap<>(); // insertion order decides ties
        for (int slot = 0; slot < lists.size(); slot++) {
            add(ranks, lists.get(slot).chunkIds(), slot, lists.size());
        }
        List<Merged> merged = new ArrayList<>(ranks.size());
        ranks.forEach((id, r) -> {
            double score = 0;
            for (int slot = 0; slot < r.length; slot++) {
                score += score(r[slot], lists.get(slot).weight(), k);
            }
            merged.add(new Merged(id, score, Arrays.stream(r).boxed().toList()));
        });
        merged.sort(Comparator.comparingDouble(Merged::score).reversed());
        return List.copyOf(merged.subList(0, Math.min(limit, merged.size())));
    }

    private static void add(Map<UUID, int[]> ranks, List<UUID> list, int slot, int slots) {
        for (int i = 0; i < list.size(); i++) {
            int[] r = ranks.computeIfAbsent(list.get(i), id -> new int[slots]);
            if (r[slot] == 0) {
                r[slot] = i + 1; // a list holds a chunk once; if not, its best rank counts
            }
        }
    }

    /** What one list adds for a chunk at {@code rank} (0 when the list does not hold it). */
    public static double score(int rank, double weight, int k) {
        return rank == 0 ? 0 : weight / (k + rank);
    }
}
