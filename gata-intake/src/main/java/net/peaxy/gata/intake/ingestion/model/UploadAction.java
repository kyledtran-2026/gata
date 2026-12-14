package net.peaxy.gata.intake.ingestion.model;

/** What an upload or a synced item did (Phase 1 design, section 5.2, and the source design). */
public enum UploadAction {
    /** New document, version 1, run 1. */
    CREATED,
    /** Content differs from the latest version: new version, run 1. */
    NEW_VERSION,
    /** Same content, incrementRun=true: new run of the latest version. */
    NEW_RUN,
    /** Same content, latest run completed: nothing done. */
    EXISTING,
    /** Same content, latest run failed: that run continues from its failed step. */
    RETRIGGERED,
    /** Same content, latest run still processing: nothing done. */
    IN_PROGRESS,
    /** The source's version token equals the stored one: the content was not read. */
    UNCHANGED,
    /** The document was retired by hand; a sync does not bring it back. */
    SKIPPED
}
