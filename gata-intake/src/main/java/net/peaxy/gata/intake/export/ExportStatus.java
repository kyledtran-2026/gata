package net.peaxy.gata.intake.export;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * Where an export job stands: gata_export_jobs.status. Its own enum rather than a shared job status,
 * because each queue's statuses are checked against its own column.
 */
@Catalogued(name = "exportStatus", description = "Where an export job stands.", columns = "gata_export_jobs.status")
public enum ExportStatus implements CodedValue {

    PENDING("Waiting",
            "Requested; waiting to be claimed."),
    RUNNING("Running",
            "A worker holds the job and is writing the bundle."),
    DONE("Done",
            "The bundle is in the object store."),
    FAILED("Failed",
            "The export failed; see the error.");

    private final String label;
    private final String description;

    ExportStatus(String label, String description) {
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
