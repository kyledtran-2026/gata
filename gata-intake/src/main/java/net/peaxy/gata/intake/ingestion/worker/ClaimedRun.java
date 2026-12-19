package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.ingestion.step.Step;

import java.util.UUID;

/**
 * A run this worker has just claimed: its step to execute, the attempt number, and whether the
 * step is one of the run's optional steps (a Fail then skips the step instead of failing the run).
 */
public record ClaimedRun(UUID runId, Step step, int attempt, boolean optional) {
}
