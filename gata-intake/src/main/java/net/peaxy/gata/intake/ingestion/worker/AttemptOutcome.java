package net.peaxy.gata.intake.ingestion.worker;

/**
 * How a step attempt ended, stored in gata_ingestion_step_log.outcome. The log's status only says
 * DONE or FAILED; metrics need to know whether a failure was the document's or a model's problem,
 * whether it stopped the run, or whether the worker simply went away.
 */
public enum AttemptOutcome {

    /** The step finished. */
    DONE,
    /** An optional step could not process this document; the step counts as done and the run goes on. */
    SKIPPED,
    /** A temporary problem; the step runs again after a backoff. */
    RETRY,
    /** A temporary problem at the last allowed attempt; the run is FAILED. */
    GAVE_UP,
    /** A permanent problem on a required step; the run is FAILED. */
    FAIL,
    /** The worker stopped heartbeating, or another worker took the run over. */
    LEASE_LOST,
    /** The instance shut down; the run was given back without counting the attempt. */
    INTERRUPTED,
    /**
     * A service the step needs did not answer; the service is paused and the run was given back
     * without counting the attempt.
     */
    PAUSED;

    /**
     * The log status that goes with the outcome. Derived rather than passed beside it, so the two
     * columns cannot disagree; gata_ingestion_step_log_outcome_ck checks the same rule.
     */
    public String status() {
        return this == DONE || this == SKIPPED ? "DONE" : "FAILED";
    }
}
