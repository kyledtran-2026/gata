package net.peaxy.gata.intake.source;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** gata_source_syncs.trigger. */
@Catalogued(name = "syncTrigger", description = "What started a source sync.",
        columns = "gata_source_syncs.trigger")
public enum SyncTrigger implements CodedValue {

    /** The source's interval. */
    SCHEDULE("Scheduled",
            "Started by the source's sync interval."),
    /** POST /sources/{id}/sync. */
    API("Requested",
            "Started through the API (POST /sources/{id}/sync).");

    private final String label;
    private final String description;

    SyncTrigger(String label, String description) {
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
