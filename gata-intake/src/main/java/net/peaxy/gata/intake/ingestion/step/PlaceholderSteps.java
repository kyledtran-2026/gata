package net.peaxy.gata.intake.ingestion.step;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Handlers for steps that do no work of their own, so runs can pass through to completion.
 */
@Configuration
public class PlaceholderSteps {

    /** Passes a step through unchanged; the record's {@code step()} is the handler's. */
    public record NoOpStep(Step step) implements StepHandler {
        @Override
        public StepResult execute(RunContext context) {
            return StepResult.done();
        }
    }

    /** The last step. The worker marks the run complete and sets the document's active run when this returns. */
    @Bean
    StepHandler completedStep() {
        return new NoOpStep(Step.last());
    }
}
