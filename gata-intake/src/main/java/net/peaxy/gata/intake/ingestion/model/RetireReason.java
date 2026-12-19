package net.peaxy.gata.intake.ingestion.model;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** gata_documents.retired_reason. */
@Catalogued(name = "retireReason", description = "Why a document was retired, which decides what restores it.",
        columns = "gata_documents.retired_reason")
public enum RetireReason implements CodedValue {

    MISSING("Missing from source",
            "Absent from a complete listing of its source. A sync that lists it again restores it."),
    MANUAL("Retired by hand", "Retired through the API, or its source was deleted. Only the API restores it."),
    PARENT("Parent retired",
            "Its parent page or issue was retired. Restored with the parent or by a sync that lists it.");

    private final String label;
    private final String description;

    RetireReason(String label, String description) {
        this.label = label;
        this.description = description;
    }

    /** Whether a sync that lists the document again may restore it. */
    public boolean restoredBySync() {
        return this != MANUAL;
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
