package net.peaxy.gata.intake.tenant;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** The kinds of rows in gata_tenant_events. */
@Catalogued(name = "tenantEvent", description = "What was done to a customer or project as a whole.",
        columns = "gata_tenant_events.event")
public enum TenantEvent implements CodedValue {

    DISABLED("Disabled",
            "Its keys stopped working and its ingestion paused."),
    ENABLED("Enabled",
            "Its keys work and its ingestion goes on."),
    DELETED("Deleted",
            "It was deleted and its keys were revoked.");

    private final String label;
    private final String description;

    TenantEvent(String label, String description) {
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
