package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * How a step attempt ended, stored in gata_ingestion_step_log.outcome. The log's status only says
 * DONE or FAILED; metrics need to know whether a failure was the document's or a model's problem,
 * whether it stopped the run, or whether the worker simply went away.
 */
@Catalogued(name = "attemptOutcome", description = "How one attempt of a step ended.",
        columns = "gata_ingestion_step_log.outcome")
public enum AttemptOutcome implements CodedValue {

    DONE("Done", "The step finished."),
    SKIPPED("Skipped",
            "An optional step could not process this document; the step counts as done and the run goes on."),
    RETRY("Retry", "A temporary problem; the step runs again after a backoff."),
    GAVE_UP("Gave up", "A temporary problem at the last allowed attempt; the run is FAILED."),
    FAIL("Failed", "A permanent problem on a required step; the run is FAILED."),
    LEASE_LOST("Lease lost", "The worker stopped heartbeating, or another worker took the run over."),
    INTERRUPTED("Interrupted", "The instance shut down; the run was given back without counting the attempt."),
    PAUSED("Service paused",
            "A service the step needs did not answer; the service is paused and the run was given back "
                    + "without counting the attempt.");

    private final String label;
    private final String description;

    AttemptOutcome(String label, String description) {
        this.label = label;
        this.description = description;
    }

    /**
     * The log status that goes with the outcome. Derived rather than passed beside it, so the two
     * columns cannot disagree; gata_ingestion_step_log_outcome_ck checks the same rule.
     */
    public AttemptStatus status() {
        return this == DONE || this == SKIPPED ? AttemptStatus.DONE : AttemptStatus.FAILED;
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
