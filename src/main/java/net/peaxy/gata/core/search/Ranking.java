package net.peaxy.gata.core.search;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Turns a query's candidate lists into one ranked result for a {@link SearchMode}. Takes lists,
 * not a store: GATA-IN's retrievals read pgvector and Postgres full text, a GATA-CHAT flavor reads
 * its own store, and both rank here, so a setting GATA-IN's evaluation picked behaves the same in
 * GATA-CHAT. Each application attaches its own chunk details to the ids afterwards.
 */
public final class Ranking {

    private Ranking() {
    }

    /**
     * Ranks for a mode, best first, at most {@code limit} chunks. Scores are the mode's own:
     * <ul>
     * <li>VECTOR without questions (weight 0, or no question found, as in a project without
     *     questions): the content list's cosine distance, lower is closer, so the score keeps one
     *     meaning per result list;</li>
     * <li>KEYWORD: the keyword list's score, higher is better;</li>
     * <li>HYBRID, and VECTOR with questions: the fused reciprocal rank ({@link Rrf}), higher is better.</li>
     * </ul>
     *
     * @param content        content vector list, closest first
     * @param questions      chunks of the question vector list, closest first; ignored at weight 0
     * @param keyword        keyword list, best first
     * @param rrfK           the RRF constant
     * @param questionWeight weight of the question list; content and keywords weigh 1
     */
    public static List<Rrf.Fused> rank(SearchMode mode, List<Ranked> content, List<UUID> questions,
                                       List<Ranked> keyword, int limit, int rrfK, double questionWeight) {
        List<UUID> contentIds = content.stream().map(Ranked::chunkId).toList();
        List<UUID> questionIds = questionWeight > 0 ? questions : List.of();
        Rrf.Weights weights = Rrf.Weights.withQuestions(questionWeight);
        return switch (mode) {
            case VECTOR -> questionIds.isEmpty() ? single(content, limit, true)
                    : Rrf.fuse(contentIds, questionIds, List.of(), weights, rrfK, limit);
            case KEYWORD -> single(keyword, limit, false);
            case HYBRID -> Rrf.fuse(contentIds, questionIds, keyword.stream().map(Ranked::chunkId).toList(),
                    weights, rrfK, limit);
        };
    }

    /**
     * Merges rows from several queries of one list by distance, closest first, each chunk once, at
     * most {@code limit}. GATA-IN embeds a query once per distinct project instruction and searches
     * each group's projects with its own vector; the groups' lists merge here, which is sound
     * because they come from one embedding space, so their distances compare.
     */
    public static <T> List<T> closest(List<T> rows, Function<T, UUID> id, Function<T, Double> distance, int limit) {
        List<T> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparing(distance));
        Set<UUID> seen = new LinkedHashSet<>();
        return sorted.stream().filter(r -> seen.add(id.apply(r))).limit(limit).toList();
    }

    private static List<Rrf.Fused> single(List<Ranked> list, int limit, boolean content) {
        List<Rrf.Fused> out = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, list.size()); i++) {
            Ranked r = list.get(i);
            out.add(new Rrf.Fused(r.chunkId(), r.score(), content ? i + 1 : 0, 0, content ? 0 : i + 1));
        }
        return out;
    }
}
