package net.peaxy.gata.core.release;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * Why an ACTIVE document was left out of a release. In {@code gata-core} because the manifest's
 * {@code excluded[].reason} carries it to GATA-CHAT.
 */
@Catalogued(name = "releaseExclusionReason", description = "Why an active document was left out of a release.",
        columns = "gata_release_documents.exclusion_reason")
public enum ExclusionReason implements CodedValue {

    /** No run of the document has completed, so it has no chunks to release. */
    NO_ACTIVE_RUN("No completed run",
            "No run of the document has completed, so it has no chunks to release."),
    /** The active run has no complete set of content vectors in the release's embedding space. */
    NOT_EMBEDDED("Not embedded",
            "The active run's chunks are not all embedded in the release's embedding space."),
    /** The active run's questions are not all embedded in the release's space. */
    QUESTIONS_MISSING("Questions not embedded",
            "The active run's questions are not all embedded in the release's embedding space.");

    private final String label;
    private final String description;

    ExclusionReason(String label, String description) {
        this.label = label;
        this.description = description;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public String label() {
        return label;
    }

    @Override
    public String description() {
        return description;
    }
}
