package net.peaxy.gata.intake.ingestion.model;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** gata_documents.status. */
@Catalogued(name = "documentStatus", description = "Whether a document is searched and released.",
        columns = "gata_documents.status")
public enum DocumentStatus implements CodedValue {

    ACTIVE("Active", "Searched and released."),
    RETIRED("Retired", "Not searched or released; versions, runs and the active run are kept for a restore.");

    private final String label;
    private final String description;

    DocumentStatus(String label, String description) {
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
