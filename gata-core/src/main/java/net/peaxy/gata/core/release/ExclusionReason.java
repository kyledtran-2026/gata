package net.peaxy.gata.core.release;

/** Why an ACTIVE document was left out of a release. */
public enum ExclusionReason {
    /** No run of the document has completed, so it has no chunks to release. */
    NO_ACTIVE_RUN,
    /** The active run has no complete set of content vectors in the release's embedding space. */
    NOT_EMBEDDED,
    /** The active run's questions are not all embedded in the release's space. */
    QUESTIONS_MISSING
}
