package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.ingestion.model.RunStepResult.Status;
import net.peaxy.gata.intake.ingestion.step.ItemCounts;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import org.jspecify.annotations.Nullable;

import java.util.function.Supplier;

/**
 * What the worker does with a step's result: how the attempt closes, what happens to the run, and
 * the step's row in gata_run_step_results. This is the decision table of the step-outcomes design
 * as one pure function, so each cell is a unit test and the worker only carries the decision out.
 *
 * <table>
 *   <caption>Step result by step kind</caption>
 *   <tr><th>Result</th><th>Required step</th><th>Optional step</th></tr>
 *   <tr><td>Done, no failed items</td><td>DONE, run moves on</td><td>the same</td></tr>
 *   <tr><td>Done, failed items</td><td>PARTIAL, run moves on</td><td>the same</td></tr>
 *   <tr><td>Retry, attempts left</td><td>retried, no result row</td><td>the same</td></tr>
 *   <tr><td>Retry, last attempt</td><td>FAILED, run FAILED</td><td>the same</td></tr>
 *   <tr><td>Fail</td><td>FAILED, run FAILED</td><td>SKIPPED, run moves on</td></tr>
 *   <tr><td>Paused, pauses left</td><td>PAUSED, run waits for the service, no result row</td><td>the same</td></tr>
 *   <tr><td>Paused, no pauses left</td><td>as Retry</td><td>the same</td></tr>
 * </table>
 *
 * <p>A retry or a pause writes no result: the step is still under way, and a row from an earlier
 * run of the step was deleted when the step was refreshed or retriggered.
 *
 * <p>A pause does not count as an attempt, so an outage of any length fails no run. But a service
 * that answers its probe and still refuses this step every time (a document that makes the model
 * server return 500) would pause the run forever and keep its lane full. After
 * {@code gata.worker.services.max-pauses-per-step} pauses of the same step, a pause counts as a
 * retry, and the run can give up like any other.
 *
 * @param attempt      how the step log closes the attempt
 * @param attemptError the step log's error: the handler's reason; null for DONE
 * @param run          what happens to the run
 * @param runError     the run's error: null when the run goes on, else what the run status shows
 * @param row          the step's result row, or null when there is none to write (a retry)
 */
public record StepDecision(AttemptOutcome attempt, @Nullable String attemptError, RunAction run,
                           @Nullable String runError, @Nullable Row row) {

    /** The run update that goes with the decision. */
    public enum RunAction {
        /** The step is done (finished, partial, or skipped); the claim moves the run on. */
        DONE,
        /** Back to PENDING after a backoff. */
        RETRY,
        /** Back to PENDING until the service's next probe, without counting the attempt. */
        PAUSE,
        /** The run stops as FAILED. */
        FAILED
    }

    /**
     * A gata_run_step_results row.
     *
     * @param items   null for a step without items (all four counts NULL)
     * @param error   null exactly when the status is DONE, as gata_run_step_results_error_ck requires
     */
    public record Row(Status status, @Nullable ItemCounts items, @Nullable String error) {

        public Row {
            if ((status == Status.DONE) != (error == null)) {
                throw new IllegalArgumentException("A " + status + " result " + (error == null ? "needs" : "has no")
                        + " error");
            }
            if (status == Status.PARTIAL && (items == null || items.failed() == 0)) {
                throw new IllegalArgumentException("A PARTIAL result needs failed items");
            }
        }
    }

    /**
     * @param attempt     the attempt number that produced {@code result}
     * @param maxAttempts {@code gata.worker.max-attempts}
     * @param over        " over 12 min 41 s" for the give-up message; computed only when the run gives up
     */
    public static StepDecision of(StepResult result, boolean optional, int attempt, int maxAttempts,
                                  Supplier<String> over) {
        return of(result, optional, attempt, maxAttempts, 0, Integer.MAX_VALUE, over);
    }

    /**
     * @param pauses    earlier pauses of this run's step ({@code PAUSED} attempts in the step log)
     * @param maxPauses {@code gata.worker.services.max-pauses-per-step}
     */
    public static StepDecision of(StepResult result, boolean optional, int attempt, int maxAttempts, int pauses,
                                  int maxPauses, Supplier<String> over) {
        return switch (result) {
            case StepResult.Done done -> {
                ItemCounts items = done.items();
                Row row = items != null && items.failed() > 0
                        ? new Row(Status.PARTIAL, items, items.partialError())
                        : new Row(Status.DONE, items, null);
                yield new StepDecision(AttemptOutcome.DONE, null, RunAction.DONE, null, row);
            }
            case StepResult.Retry retry when attempt >= maxAttempts -> {
                String error = "Gave up after " + attempt + " attempts" + over.get() + ": " + retry.reason();
                yield new StepDecision(AttemptOutcome.GAVE_UP, retry.reason(), RunAction.FAILED, error,
                        new Row(Status.FAILED, null, error));
            }
            case StepResult.Retry retry ->
                    new StepDecision(AttemptOutcome.RETRY, retry.reason(), RunAction.RETRY, retry.reason(), null);
            case StepResult.Fail fail when optional -> new StepDecision(AttemptOutcome.SKIPPED, fail.reason(),
                    RunAction.DONE, null, new Row(Status.SKIPPED, null, fail.reason()));
            case StepResult.Fail fail -> new StepDecision(AttemptOutcome.FAIL, fail.reason(), RunAction.FAILED,
                    fail.reason(), new Row(Status.FAILED, null, fail.reason()));
            case StepResult.Paused paused when pauses >= maxPauses -> of(new StepResult.Retry(paused.reason()
                            + " (paused " + pauses + " times; " + paused.service()
                            + " answers its probe but not this step)"), optional, attempt, maxAttempts, over);
            case StepResult.Paused paused ->
                    new StepDecision(AttemptOutcome.PAUSED, paused.reason(), RunAction.PAUSE, paused.reason(), null);
        };
    }
}
