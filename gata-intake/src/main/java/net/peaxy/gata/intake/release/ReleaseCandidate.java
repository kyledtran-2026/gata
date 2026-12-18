package net.peaxy.gata.intake.release;

import net.peaxy.gata.core.release.ExclusionReason;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.UUID;

/**
 * An ACTIVE document of the project as a release sees it: its active run and what step 700 recorded
 * for that run in the release's embedding space.
 *
 * @param runId           the document's active run; null when no run has completed
 * @param chunks          chunks of the run
 * @param vectors         gata_run_embeddings.vectors in the space (content and question); null without a row
 * @param questions       questions of the run's chunks
 * @param questionVectors QUESTION vectors among vectors; null without a row
 */
public record ReleaseCandidate(UUID documentId, String title, boolean required, @Nullable UUID versionId,
                               int versionNo, @Nullable UUID runId, int chunks, @Nullable Integer vectors,
                               int questions, @Nullable Integer questionVectors) {

    /** Why the document cannot be released; empty when it can. */
    public Optional<ExclusionReason> exclusion() {
        if (runId == null) {
            return Optional.of(ExclusionReason.NO_ACTIVE_RUN);
        }
        if (vectors == null || questionVectors == null || vectors - questionVectors < chunks) {
            return Optional.of(ExclusionReason.NOT_EMBEDDED);
        }
        if (questionVectors < questions) {
            return Optional.of(ExclusionReason.QUESTIONS_MISSING);
        }
        return Optional.empty();
    }
}
