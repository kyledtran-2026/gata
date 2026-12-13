package net.peaxy.gata.intake.ingestion.step;

import java.util.Map;

/** Outcome of one step attempt. The worker turns it into the run's next state. */
public sealed interface StepResult {

    /** The step finished; {@code details} goes to the step log. */
    record Done(Map<String, Object> details) implements StepResult {
    }

    /** A temporary problem; the step runs again after a backoff, up to gata.worker.max-attempts. */
    record Retry(String reason) implements StepResult {
    }

    /** A permanent problem; the run stops as FAILED until it is retriggered. */
    record Fail(String reason) implements StepResult {
    }

    static StepResult done() {
        return new Done(Map.of());
    }

    static StepResult done(Map<String, Object> details) {
        return new Done(details);
    }

    static StepResult retry(String reason) {
        return new Retry(reason);
    }

    static StepResult fail(String reason) {
        return new Fail(reason);
    }
}
