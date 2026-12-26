package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.Rrf;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * One result, with where it came from and how each retrieval ranked it.
 *
 * @param rank            1-based position in the result
 * @param fusedRank       its position before the reranker; the same as {@code rank} order when nothing
 *                        was reranked
 * @param rerankScore     the reranker's score, 0 to 1, which then decides the order; null for a chunk
 *                        beyond the candidates it reads, and when nothing was reranked
 * @param score           the mode's score: cosine distance of the content vector (VECTOR without
 *                        questions, lower is closer), BM25 in [0, 1) plus code matches (KEYWORD), or
 *                        the fused reciprocal rank (HYBRID, and VECTOR with questions; higher is better)
 * @param contentRank     rank in the content vector list; 0 when it was not there
 * @param questionRank    rank in the question vector list; 0 when it was not there or questions were
 *                        not searched
 * @param keywordRank     rank in the keyword list; 0 when it was not there
 * @param scopedRanks     ranks in the same lists read within the documents the query names
 * @param matchedQuestion the chunk's generated question closest to the query, when the question list
 *                        ranked it: shows why a chunk was found through its questions
 * @param images          images that come with the chunk, strongest link first, then in document
 *                        order (gata_chunk_images); empty when it has none
 * @param copies          the other candidates with the same text, when duplicates are merged
 */
public record SearchHit(int rank, int fusedRank, @Nullable Double rerankScore, double score, int contentRank,
                        int questionRank, int keywordRank, Rrf.ScopedRanks scopedRanks,
                        @Nullable String matchedQuestion, UUID chunkId, UUID documentId, String document,
                        UUID projectId, int ordinal, String kind, String sectionPath, List<String> pageLabels,
                        String header, String text, List<ChunkImage> images, List<Copy> copies) {

    /** Where else the hit's text is printed. */
    public record Copy(UUID chunkId, UUID documentId, String document, String sectionPath, List<String> pageLabels) {
    }

    public SearchHit {
        pageLabels = List.copyOf(pageLabels);
        images = List.copyOf(images);
        copies = List.copyOf(copies);
    }
}
