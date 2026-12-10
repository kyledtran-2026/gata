package local.kdt.gata.search;

import java.util.List;
import java.util.UUID;

/**
 * One result, with where it came from and how each retrieval ranked it.
 *
 * @param rank        1-based position in the result
 * @param score       the mode's score: cosine distance (VECTOR, lower is closer), ts_rank_cd plus
 *                    code matches (KEYWORD), or fused reciprocal rank (HYBRID)
 * @param vectorRank  rank in the vector list; 0 when it was not there
 * @param keywordRank rank in the keyword list; 0 when it was not there
 */
public record SearchHit(int rank, double score, int vectorRank, int keywordRank, UUID chunkId, UUID documentId,
                        String document, UUID projectId, int ordinal, String kind, String sectionPath,
                        List<String> pageLabels, String header, String text) {

    public SearchHit {
        pageLabels = List.copyOf(pageLabels);
    }
}
