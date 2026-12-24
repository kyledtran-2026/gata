package net.peaxy.gata.intake.ingestion.status;

import com.fasterxml.jackson.annotation.JsonProperty;
import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.ingestion.model.RunStepResult;
import net.peaxy.gata.intake.ingestion.model.StepStatus;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.security.access.Scope;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Responses of the pipeline status endpoints ({@link PipelineStatusController}).
 *
 * <p>Durations are whole seconds ({@code ...Seconds}), not ISO-8601 strings: a UI formats and sorts
 * plain numbers without parsing, and the views already cut intervals to whole seconds. Times are
 * UTC instants. A null field means "does not apply", for example item counts on a step that does
 * not report progress.
 *
 * <p>A step is written as its id ({@code "step": 400}), with its code beside it ({@code "stepCode":
 * "chunk"}), both from the record's {@link Step}.
 */
public final class PipelineStatus {

    private PipelineStatus() {
    }

    /**
     * Run states as gata_run_status derives them. An enum rather than a string so a bad
     * {@code ?state=} is rejected with 400 before any SQL runs, and code that reacts to states uses
     * exhaustive switches. Not stored: the view derives it.
     */
    @Catalogued(name = "runState", description = "Where a run stands, as the pipeline status shows it.")
    public enum State implements CodedValue {

        RUNNING("Running", "A worker is on the step."),
        QUEUED("Queued", "Waiting for a free worker slot for its next step, or put back by a refresh."),
        RETRY_WAIT("Waiting to retry", "A temporary failure; tried again after retryInSeconds."),
        HELD("Held", "Stopped at holdAfterStep until released."),
        DISABLED("Disabled", "Its project or customer is disabled; goes on from the same step once enabled."),
        FAILED("Failed", "Stopped until retriggered or refreshed; see error."),
        COMPLETED("Completed", "Every step's result is DONE."),
        COMPLETED_WITH_GAPS("Completed with gaps",
                "Completed and searchable, with a PARTIAL or SKIPPED step result (gapSteps); a refresh in "
                        + "FAILED mode from such a step fills the gap.");

        private final String label;
        private final String description;

        State(String label, String description) {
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

        /** COMPLETED or COMPLETED_WITH_GAPS: the run is at step 1000 (completed) and no worker will claim it again. */
        public boolean isCompleted() {
            return this == COMPLETED || this == COMPLETED_WITH_GAPS;
        }
    }

    /** Where a step of the run's step list stands, relative to the run's current step. Not stored. */
    @Catalogued(name = "stepPhase", description = "Where a step of a run's step list stands, relative to its current step.")
    public enum StepPhase implements CodedValue {

        DONE("Done", "Before the current step, or the current step and DONE."),
        CURRENT("Current", "The current step, not yet DONE; the run's state says how it stands."),
        NOT_STARTED("Not started",
                "After the current step. Timings shown for it are from an earlier pass, before a refresh.");

        private final String label;
        private final String description;

        StepPhase(String label, String description) {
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

    /**
     * One row of gata_run_status.
     *
     * @param gapSteps steps whose result is PARTIAL or SKIPPED, in step order; empty when none
     */
    public record Run(UUID runId, UUID projectId, String project, UUID documentId, String document,
                      int versionNo, int runNo, State state, Step step, String stepStatus,
                      int stepPosition, int stepCount, @Nullable Step nextStep, int attempts,
                      @Nullable Integer itemsTotal, @Nullable Integer itemsDone, @Nullable Integer itemsFailed,
                      @Nullable BigDecimal percent, @Nullable Long stepElapsedSeconds,
                      @Nullable Long stepRemainingSeconds, @Nullable String lastItem,
                      @Nullable Long sinceLastItemSeconds, @Nullable Long runElapsedSeconds,
                      @Nullable Long runWaitingSeconds, @Nullable Step holdAfterStep,
                      @Nullable String refreshMode, @Nullable Long retryInSeconds, @Nullable String error,
                      Instant created, @Nullable Instant completedAt, List<Step> gapSteps) {

        public Run {
            gapSteps = List.copyOf(gapSteps);
        }

        @JsonProperty
        public String stepCode() {
            return step.code();
        }

        @JsonProperty
        public @Nullable String nextStepCode() {
            return nextStep == null ? null : nextStep.code();
        }

        @JsonProperty
        public @Nullable String holdAfterStepCode() {
            return holdAfterStep == null ? null : holdAfterStep.code();
        }
    }

    /** A run with every step of its step list, in order. */
    public record RunDetail(Run run, List<StepTime> steps) {

        public RunDetail {
            steps = List.copyOf(steps);
        }
    }

    /**
     * One step of a run's step list with its time from gata_run_step_times, all attempts together,
     * and its result from gata_run_step_results. Step 100 (upload) and step 1000 (completed) have
     * no attempts, so their counts are 0.
     *
     * @param result where the step stands (DONE, PARTIAL, SKIPPED, FAILED) with its item counts and
     *               coverage; null while the step has not closed, and for steps 100 and 1000
     */
    public record StepTime(int position, Step step, StepPhase phase, int attempts,
                           int failedAttempts, boolean running, @Nullable Long totalSeconds,
                           @Nullable Long doneSeconds, @Nullable Instant firstStarted,
                           @Nullable Instant lastFinished, @Nullable RunStepResult result) {

        @JsonProperty
        public String stepCode() {
            return step.code();
        }

        /** Phase from the step's position and the run's current position and step status. */
        public static StepPhase phase(int position, int currentPosition, String currentStepStatus) {
            if (position < currentPosition) {
                return StepPhase.DONE;
            }
            if (position > currentPosition) {
                return StepPhase.NOT_STARTED;
            }
            return StepStatus.DONE.code().equals(currentStepStatus) ? StepPhase.DONE : StepPhase.CURRENT;
        }
    }

    /** One row of gata_ingestion_step_log: a single attempt of a step, with its details. */
    public record Attempt(UUID id, Step step, int attempt, String status,
                          @Nullable String workerId, Instant startedAt, @Nullable Instant finishedAt,
                          long durationSeconds, @Nullable String error, @Nullable Integer progressTotal,
                          int progressDone, int progressFailed, @Nullable String lastItem, JsonNode details) {

        @JsonProperty
        public String stepCode() {
            return step.code();
        }
    }

    /**
     * A step attempt running now, with its worker's lease.
     *
     * @param leaseExpiresInSeconds negative when the lease has run out: the worker stopped
     *                              heartbeating (crashed or was killed) and another instance may
     *                              take the run over on its next poll
     * @param sinceLastItemSeconds  for steps that report progress, time since an item finished;
     *                              growing well past the average per item means a slow or stuck
     *                              model call
     */
    public record ActiveAttempt(UUID runId, UUID projectId, String project, String document, Step step,
                                int attempt, @Nullable String workerId, Instant startedAt,
                                long elapsedSeconds, @Nullable Integer itemsTotal, @Nullable Integer itemsDone,
                                @Nullable Integer itemsFailed, @Nullable BigDecimal percent,
                                @Nullable Long remainingSeconds, @Nullable String lastItem,
                                @Nullable Long sinceLastItemSeconds, long leaseExpiresInSeconds,
                                boolean leaseExpired) {

        @JsonProperty
        public String stepCode() {
            return step.code();
        }
    }

    /**
     * Counts of runs by state, and the work waiting at each step.
     *
     * @param states every state with its count, zero included, so a UI draws a fixed set of tiles
     * @param steps  steps with unfinished runs, by step id
     */
    public record Summary(Instant at, int total, Map<State, Integer> states, List<StepQueue> steps) {

        public Summary {
            // EnumMap keeps declaration order, so the JSON lists states the same way every time.
            states = Collections.unmodifiableMap(new EnumMap<>(states));
            steps = List.copyOf(steps);
        }
    }

    /**
     * Unfinished runs at one step. A QUEUED run counts at the step it waits to start (its next
     * step), not the one it finished, so {@code queued} against {@code limit} shows where workers
     * are the bottleneck.
     *
     * @param disabled runs of a disabled project or customer; a DISABLED run counts at the step it goes on with
     * @param limit    this instance's concurrency for the step (gata.worker.concurrency); with several
     *                 instances the cluster runs up to the sum of theirs
     */
    public record StepQueue(Step step, int running, int queued, int retryWait, int held, int disabled, int failed,
                            int limit) {

        @JsonProperty
        public String stepCode() {
            return step.code();
        }
    }

    /**
     * Filters of {@code GET /pipeline/runs}; {@code GET /pipeline/summary} uses only the tenant
     * filters and {@code latest}.
     *
     * @param customerId only runs of this customer's projects. Not a request parameter: set from the
     *                   caller's key by {@link #within}, so a customer key sees its customer only
     * @param open       leave out completed runs, with or without gaps
     * @param latest     only the newest run of each document, so older runs of a re-uploaded or
     *                   re-run document do not count twice
     * @param before     only runs created before this instant: the {@code created} of the last row of
     *                   the previous page
     */
    public record RunFilter(List<State> states, @Nullable UUID customerId, @Nullable UUID projectId,
                            @Nullable UUID documentId, boolean open, boolean latest, @Nullable Instant before,
                            int limit) {

        public RunFilter {
            states = List.copyOf(states);
        }

        /** The filter as a request gives it: no customer, which only the caller's key decides. */
        public RunFilter(List<State> states, @Nullable UUID projectId, @Nullable UUID documentId, boolean open,
                         boolean latest, @Nullable Instant before, int limit) {
            this(states, null, projectId, documentId, open, latest, before, limit);
        }

        public static RunFilter scope(@Nullable UUID projectId, boolean latest) {
            return scope(null, projectId, latest);
        }

        public static RunFilter scope(@Nullable UUID customerId, @Nullable UUID projectId, boolean latest) {
            return new RunFilter(List.of(), customerId, projectId, null, false, latest, null, Integer.MAX_VALUE);
        }

        /** The same filter held to what the caller can reach ({@code AccessGuard.scope}). */
        public RunFilter within(Scope scope) {
            return new RunFilter(states, scope.customerId(), scope.projectId(), documentId, open, latest, before, limit);
        }
    }

    /** One group of the summary query: runs at a step in a state. */
    public record StateCount(Step step, State state, int runs) {
    }
}
