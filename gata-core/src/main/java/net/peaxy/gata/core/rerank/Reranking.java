package net.peaxy.gata.core.rerank;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Orders candidates by their reranker scores. Pure.
 *
 * <p>Takes scores, not a {@link Reranker}: a passage's score does not depend on how many are sent, so
 * an evaluation scores the longest list once and orders it for every depth it compares.
 */
public final class Reranking {

    /**
     * A candidate in its new place.
     *
     * @param score     the reranker's score; null for a candidate beyond the depth
     * @param fusedRank its rank before, from 1
     */
    public record Reranked<T>(T item, @Nullable Double score, int fusedRank) {
    }

    private Reranking() {
    }

    /**
     * The first {@code depth} candidates by score, best first; equal scores keep their order. The
     * candidates after them follow as they were.
     *
     * @param candidates best first, as fused
     * @param scores     of the first candidates, at least as many as are ordered
     */
    public static <T> List<Reranked<T>> order(List<T> candidates, List<Double> scores, int depth) {
        if (depth < 1) {
            throw new IllegalArgumentException("depth must be at least 1, not " + depth);
        }
        int scored = Math.min(depth, candidates.size());
        if (scores.size() < scored) {
            throw new IllegalArgumentException(scores.size() + " scores for " + scored + " candidates");
        }
        List<Reranked<T>> out = new ArrayList<>(candidates.size());
        for (int i = 0; i < scored; i++) {
            out.add(new Reranked<>(candidates.get(i), scores.get(i), i + 1));
        }
        out.sort(Comparator.comparingDouble((Reranked<T> r) -> r.score()).reversed()); // stable
        for (int i = scored; i < candidates.size(); i++) {
            out.add(new Reranked<>(candidates.get(i), null, i + 1));
        }
        return out;
    }
}
