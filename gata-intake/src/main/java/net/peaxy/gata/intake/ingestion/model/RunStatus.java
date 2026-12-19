package net.peaxy.gata.intake.ingestion.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import net.peaxy.gata.intake.ingestion.step.ModelService;
import net.peaxy.gata.intake.ingestion.step.Step;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Response of GET /runs/{runId}.
 *
 * <p>Steps are written as their ids ({@code "currentStep": 400}), with the code beside them
 * ({@code "currentStepCode": "chunk"}) taken from the same {@link Step}, so the two cannot disagree.
 *
 * @param completeness  COMPLETE or COMPLETE_WITH_GAPS once the run has completed; null before
 * @param steps         every attempt, oldest first: how the run got where it is
 * @param results       the result of each step that has one, in step order: where the run stands
 * @param lane          the lane the run is in, or waits to enter ({@code gata.worker.lanes}); null when neither
 * @param queuePosition the run's place among the runs waiting for {@code lane}, 1 being the next to
 *                      enter; null when it is in the lane or waits for none
 * @param waitingFor    the paused service the run's next step needs; null when that service is not
 *                      paused or the step needs none
 */
public record RunStatus(UUID runId, UUID documentId, String originalFilename, int versionNo, int runNo,
                        Step currentStep, StepStatus stepStatus, int attempts, String error,
                        boolean active, Instant created, Instant updated, Instant completedAt,
                        @Nullable Completeness completeness, List<StepAttempt> steps, List<RunStepResult> results,
                        @Nullable String lane, @Nullable Integer queuePosition, @Nullable ModelService waitingFor) {

    public RunStatus {
        steps = List.copyOf(steps);
        results = List.copyOf(results);
    }

    /** A status read from the run alone, before what it waits for is known ({@link #withWaits}). */
    public RunStatus(UUID runId, UUID documentId, String originalFilename, int versionNo, int runNo,
                     Step currentStep, StepStatus stepStatus, int attempts, String error,
                     boolean active, Instant created, Instant updated, Instant completedAt,
                     @Nullable Completeness completeness, List<StepAttempt> steps, List<RunStepResult> results) {
        this(runId, documentId, originalFilename, versionNo, runNo, currentStep, stepStatus, attempts, error, active,
                created, updated, completedAt, completeness, steps, results, null, null, null);
    }

    /** {@code currentStep}'s code, for a reader who does not know the ids. */
    @JsonProperty
    public String currentStepCode() {
        return currentStep.code();
    }

    /** This status with what the run waits for. */
    public RunStatus withWaits(@Nullable String lane, @Nullable Integer queuePosition,
                               @Nullable ModelService waitingFor) {
        return new RunStatus(runId, documentId, originalFilename, versionNo, runNo, currentStep, stepStatus, attempts,
                error, active, created, updated, completedAt, completeness, steps, results, lane, queuePosition,
                waitingFor);
    }

    public record StepAttempt(Step step, int attempt, String status, String workerId,
                              Instant startedAt, Instant finishedAt, String error) {

        @JsonProperty
        public String stepCode() {
            return step.code();
        }
    }
}
