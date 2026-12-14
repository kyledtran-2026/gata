package net.peaxy.gata.intake.ingestion.model;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Response of GET /runs/{runId}. */
public record RunStatus(UUID runId, UUID documentId, String originalFilename, int versionNo, int runNo,
                        int currentStep, String currentStepCode, StepStatus stepStatus, int attempts, String error,
                        boolean active, Instant created, Instant updated, Instant completedAt,
                        List<StepAttempt> steps) {

    public record StepAttempt(int step, int attempt, String status, String workerId,
                              Instant startedAt, Instant finishedAt, String error) {
    }
}
