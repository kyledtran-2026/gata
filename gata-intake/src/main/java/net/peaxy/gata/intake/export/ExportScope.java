package net.peaxy.gata.intake.export;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * What an export job bundles: gata_export_jobs.scope. Declared with the table, ahead of the export
 * service, so the startup check covers the column from the start.
 */
@Catalogued(name = "exportScope", description = "What an export bundle holds.", columns = "gata_export_jobs.scope")
public enum ExportScope implements CodedValue {

    CUSTOMER("Customer",
            "Every project of a customer."),
    PROJECT("Project",
            "One project.");

    private final String label;
    private final String description;

    ExportScope(String label, String description) {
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
