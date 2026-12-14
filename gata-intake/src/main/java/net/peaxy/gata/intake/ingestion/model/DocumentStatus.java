package net.peaxy.gata.intake.ingestion.model;

/** gata_documents.status. */
public enum DocumentStatus {
    /** Searched and released. */
    ACTIVE,
    /** Not searched or released; versions, runs and the active run are kept for a restore. */
    RETIRED
}
