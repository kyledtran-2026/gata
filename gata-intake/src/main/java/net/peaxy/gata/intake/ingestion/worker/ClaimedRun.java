package net.peaxy.gata.intake.ingestion.worker;

import java.util.UUID;

/** A run this worker has just claimed: its step to execute and the attempt number. */
public record ClaimedRun(UUID runId, int step, int attempt) {
}
