package net.peaxy.gata.intake.ingestion.step;

import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * Outcome of one step attempt. The worker turns it into the run's next state and the step's
 * result ({@code StepDecision}): what a Fail means depends on whether the step is one of the run's
 * optional steps.
 */
public sealed interface StepResult {

    /**
     * The step finished; {@code details} goes to the step log. With failed items the step's result
     * is PARTIAL and the run goes on.
     *
     * @param items what the step produced for the run, for steps that work through items; null for
     *              steps without items (parsing, chunking, completion)
     */
    record Done(Map<String, Object> details, @Nullable ItemCounts items) implements StepResult {

        public Done(Map<String, Object> details) {
            this(details, null);
        }
    }

    /**
     * A problem of the environment that does not need the step to wait for a service (too many
     * timeouts in a row, an object store error); the step runs again after a backoff, up to
     * gata.worker.max-attempts, and then the run is FAILED, whether the step is optional or not.
     */
    record Retry(String reason) implements StepResult {
    }

    /**
     * A service the step needs did not answer at all (connection refused, HTTP 429 or 5xx after the
     * client's retries, MinerU unreachable past its grace period). The worker pauses the service, so
     * no step that needs it is claimed until a probe finds it back, and puts the run back without
     * counting the attempt: an outage is not the document's problem and must not fail it.
     *
     * <p>A server that answers slowly is up: a timeout streak is a {@link Retry}.
     */
    record Paused(ModelService service, String reason) implements StepResult {
    }

    /**
     * A problem of this document that retrying cannot fix (an unreadable content list, a profile that
     * does not apply). On an optional step the step is SKIPPED and the run goes on; on a required
     * step the run stops as FAILED until it is retriggered or refreshed.
     */
    record Fail(String reason) implements StepResult {
    }

    static StepResult done() {
        return new Done(Map.of());
    }

    static StepResult done(Map<String, Object> details) {
        return new Done(details);
    }

    static StepResult done(Map<String, Object> details, ItemCounts items) {
        return new Done(details, items);
    }

    static StepResult retry(String reason) {
        return new Retry(reason);
    }

    static StepResult fail(String reason) {
        return new Fail(reason);
    }

    static StepResult paused(ModelService service, String reason) {
        return new Paused(service, reason);
    }
}
