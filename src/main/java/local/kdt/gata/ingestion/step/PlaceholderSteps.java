package local.kdt.gata.ingestion.step;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Handlers for steps that are not built yet, so runs can pass through to completion.
 * Phase 2 replaces 50 with a real handler; remove each bean as its handler is added.
 */
@Configuration
public class PlaceholderSteps {

    /** Passes a step through unchanged. */
    public record NoOpStep(int stepId) implements StepHandler {
        @Override
        public StepResult execute(RunContext context) {
            return StepResult.done();
        }
    }

    @Bean StepHandler dataEnrichmentStep() { return new NoOpStep(50); }

    /** Step 100. The worker marks the run complete and sets the document's active run when this returns. */
    @Bean
    StepHandler completedStep() {
        return new NoOpStep(100);
    }
}
