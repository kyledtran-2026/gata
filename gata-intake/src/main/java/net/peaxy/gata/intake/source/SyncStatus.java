package net.peaxy.gata.intake.source;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** gata_source_syncs.status. */
@Catalogued(name = "syncStatus", description = "Where a source sync stands, or how it ended.",
        columns = "gata_source_syncs.status")
public enum SyncStatus implements CodedValue {

    RUNNING("Running",
            "The sync is listing and fetching the source's items."),
    /** Finished; every change it found was applied. */
    DONE("Done",
            "Finished; every change it found was applied."),
    /** Finished, but the retirements it found exceeded the limit and were not applied. */
    BLOCKED("Blocked",
            "Finished, but the documents it would retire exceeded the limit, so none were retired."),
    /** The listing or the sync failed; nothing was retired. */
    FAILED("Failed",
            "The listing or the sync failed; nothing was retired.");

    private final String label;
    private final String description;

    SyncStatus(String label, String description) {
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
