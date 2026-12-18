package net.peaxy.gata.intake.ingestion.model;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Response of GET /runs/{runId}.
 *
 * @param completeness COMPLETE or COMPLETE_WITH_GAPS once the run has completed; null before
 * @param steps        every attempt, oldest first: how the run got where it is
 * @param results      the result of each step that has one, in step order: where the run stands
 */
public record RunStatus(UUID runId, UUID documentId, String originalFilename, int versionNo, int runNo,
                        int currentStep, String currentStepCode, StepStatus stepStatus, int attempts, String error,
                        boolean active, Instant created, Instant updated, Instant completedAt,
                        @Nullable Completeness completeness, List<StepAttempt> steps, List<RunStepResult> results) {

    public RunStatus {
        steps = List.copyOf(steps);
        results = List.copyOf(results);
    }

    public record StepAttempt(int step, int attempt, String status, String workerId,
                              Instant startedAt, Instant finishedAt, String error) {
    }
}
