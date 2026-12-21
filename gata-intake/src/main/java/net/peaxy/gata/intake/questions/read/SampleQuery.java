package net.peaxy.gata.intake.questions.read;

import net.peaxy.gata.core.release.ChunkKind;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * What the project sample draws from and how. Ranges are checked by the service; the repository
 * takes the query as given.
 *
 * @param seed           the same seed over the same stored questions gives the same sample in the same order
 * @param n              questions returned at most
 * @param kinds          chunk kinds to draw from; empty means every kind
 * @param maxQuestionNo  only questions numbered up to this, as a release carrying that many per chunk holds
 * @param distinctChunks at most one question per chunk, so the sample does not test one chunk several times
 * @param documentIds    documents to draw from; empty means every document of the project
 */
public record SampleQuery(long seed, int n, Set<ChunkKind> kinds, int maxQuestionNo, boolean distinctChunks,
                          List<UUID> documentIds) {

    public SampleQuery {
        kinds = Set.copyOf(kinds);
        documentIds = List.copyOf(documentIds);
    }
}
