package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * Status of one step attempt (gata_ingestion_step_log.status). Its own enum rather than
 * {@code StepStatus}, which also has PENDING: an attempt starts RUNNING and ends DONE or FAILED,
 * and the column's CHECK holds exactly these three. {@link AttemptOutcome} says how it ended.
 */
@Catalogued(name = "attemptStatus", description = "Where one attempt of a step stands.",
        columns = "gata_ingestion_step_log.status")
public enum AttemptStatus implements CodedValue {

    RUNNING("Running", "A worker is making the attempt now."),
    DONE("Done", "The attempt finished the step, or skipped an optional step."),
    FAILED("Failed", "The attempt did not finish the step; its outcome says why.");

    private final String label;
    private final String description;

    AttemptStatus(String label, String description) {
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
