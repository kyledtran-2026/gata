package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.rerank.RerankProbe;
import net.peaxy.gata.core.rerank.Reranking;
import net.peaxy.gata.core.search.Rrf;
import net.peaxy.gata.intake.rerank.RerankService;
import net.peaxy.gata.intake.search.ChunkSearchRepository.ChunkDetail;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The reranker's part of one evaluation. A passage's score does not depend on the others it is sent
 * with, so each chunk is scored once per question and every setting is ordered from those scores.
 *
 * <p>Chunks are sent in calls of the largest depth of the set, the size of a search's call at that depth,
 * so the measured time is a search's. A failed call ends the evaluation: a report that mixed reranked and
 * fused orders would mean nothing.
 */
final class EvaluationReranking {

    /**
     * @param model        the reranker's model
     * @param rightPassage score of the probe's passage that answers its question
     * @param wrongPassage score of the one that does not
     * @param passages     passages per timed call: the largest depth of the set
     * @param calls        calls of that size; smaller ones are not timed
     * @param medianMs     their median time; null without such a call
     * @param p95Ms        their 95th percentile; null without such a call
     */
    public record Use(String model, double rightPassage, double wrongPassage, int passages, int calls,
                      @Nullable Long medianMs, @Nullable Long p95Ms) {
    }

    private final RerankService reranker;
    private final RerankProbe probe;
    private final SearchFacets.Known facets;
    private final int batch;
    private final List<Long> times = new ArrayList<>();

    private EvaluationReranking(RerankService reranker, RerankProbe probe, SearchFacets.Known facets, int batch) {
        this.reranker = reranker;
        this.probe = probe;
        this.facets = facets;
        this.batch = batch;
    }

    /**
     * Checks the reranker before the first question.
     *
     * @throws SearchException.RerankerUnusable when its scores mean nothing
     */
    static EvaluationReranking start(RerankService reranker, SearchFacets.Known facets, int largestDepth) {
        try {
            return new EvaluationReranking(reranker, reranker.requireForEvaluation(), facets, largestDepth);
        } catch (IllegalStateException e) {
            throw new SearchException.RerankerUnusable(e.getMessage());
        }
    }

    /** One score per chunk for the question. */
    Map<UUID, Double> score(String question, Collection<UUID> chunkIds, Map<UUID, ChunkDetail> details) {
        Map<UUID, Double> scores = new HashMap<>();
        List<UUID> ids = List.copyOf(chunkIds);
        for (int from = 0; from < ids.size(); from += batch) {
            List<UUID> some = ids.subList(from, Math.min(ids.size(), from + batch));
            List<String> passages = some.stream().map(id -> SearchService.passage(details.get(id), facets)).toList();
            long start = System.nanoTime();
            List<Double> given = reranker.scoreForEvaluation(question, passages);
            if (some.size() == batch) {
                times.add((System.nanoTime() - start) / 1_000_000);
            }
            for (int i = 0; i < some.size(); i++) {
                scores.put(some.get(i), given.get(i));
            }
        }
        return scores;
    }

    /** The candidates with the first {@code depth} in the reranker's order. */
    static List<Rrf.Fused> order(List<Rrf.Fused> pool, Map<UUID, Double> scores, int depth) {
        List<Double> given = pool.stream().limit(depth).map(f -> scores.get(f.chunkId())).toList();
        return Reranking.order(pool, given, depth).stream().map(Reranking.Reranked::item).toList();
    }

    Use use() {
        return new Use(reranker.model(), probe.right(), probe.wrong(), batch, times.size(), percentile(times, 0.5),
                percentile(times, 0.95));
    }

    /** The smallest value that at least this share of the values does not exceed. */
    static @Nullable Long percentile(List<Long> values, double share) {
        return values.isEmpty() ? null
                : values.stream().sorted().toList().get((int) Math.ceil(share * values.size()) - 1);
    }
}
