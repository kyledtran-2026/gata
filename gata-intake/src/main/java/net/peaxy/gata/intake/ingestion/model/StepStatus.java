package net.peaxy.gata.intake.ingestion.model;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** Status of a run's current step (gata_ingestion_runs.step_status). */
@Catalogued(name = "stepStatus", description = "Where a run stands on its current step.",
        columns = "gata_ingestion_runs.step_status")
public enum StepStatus implements CodedValue {

    PENDING("Waiting", "Waiting to be claimed by a worker, possibly for a retry."),
    RUNNING("Running", "A worker is on the step."),
    DONE("Done", "The step finished; the worker moves the run to its next step. At the last step, the run is complete."),
    FAILED("Failed", "Stopped; a retrigger or a refresh continues it.");

    private final String label;
    private final String description;

    StepStatus(String label, String description) {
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
