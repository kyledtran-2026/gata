package net.peaxy.gata.intake.ingestion.model;

/** gata_documents.retired_reason. */
public enum RetireReason {
    /** Absent from a complete listing of its source. A sync that lists it again restores it. */
    MISSING,
    /** Retired through the API, or its source was deleted. Only the API restores it. */
    MANUAL,
    /** Its parent page or issue was retired. Restored with the parent or by a sync that lists it. */
    PARENT;

    /** Whether a sync that lists the document again may restore it. */
    public boolean restoredBySync() {
        return this != MANUAL;
    }
}
