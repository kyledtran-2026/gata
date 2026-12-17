package net.peaxy.gata.chat.onprem.load;

import net.peaxy.gata.chat.core.load.EvaluationResult;
import net.peaxy.gata.chat.core.load.LoadFailure;
import net.peaxy.gata.chat.core.load.LoadStep;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.UUID;

/**
 * One attempt to load a package.
 *
 * @param release    release name: customer/project/rN
 * @param step       the step that runs, or the last one that started
 * @param failure    why it failed; null unless the status is FAILED
 * @param message    the failure in words
 * @param keyId      key that signed the release; null when it is unsigned or was not loaded
 * @param evaluation scores on this install beside the release's baseline, with a warning for each that
 *                   fell too far; null when the release has no evaluation set
 */
public record ReleaseLoad(UUID id, String fileName, UUID projectId, UUID releaseId, String release, Status status,
                          @Nullable LoadStep step, @Nullable LoadFailure failure, @Nullable String message,
                          @Nullable String keyId, @Nullable EvaluationResult evaluation,
                          Instant started, @Nullable Instant finished) {

    public enum Status {
        /** Waits until another load has finished. */
        QUEUED,
        RUNNING,
        /** The release became its project's active one. */
        SUCCEEDED,
        FAILED,
        /** The application stopped before the load ended. */
        INTERRUPTED
    }
}
