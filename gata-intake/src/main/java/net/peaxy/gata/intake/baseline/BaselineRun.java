package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.intake.common.util.ContentTypeUtil;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.UUID;

/**
 * The active run of a document: what a baseline is built from.
 *
 * @param filename     the document's file name, SIMPLE's header
 * @param objectPrefix where the run's output is stored
 * @param contentType  type of the uploaded file
 * @param completedAt  when the run last finished; null while a refresh works on it
 * @param profile      the extraction profile version the run recorded
 */
public record BaselineRun(UUID documentId, String filename, UUID runId, String objectPrefix,
                          @Nullable String contentType, @Nullable Instant completedAt, @Nullable Profile profile) {

    public record Profile(UUID id, String name, int version) {
    }

    /** Why no baseline can be built for the run now; null when one can. */
    public @Nullable String notBuildable() {
        if (ContentTypeUtil.isImage(contentType)) {
            return "An uploaded image has no parsed text; only its model-written description is indexed";
        }
        if (completedAt == null) {
            return "The run is being refreshed; build again when it has finished";
        }
        return null;
    }
}
