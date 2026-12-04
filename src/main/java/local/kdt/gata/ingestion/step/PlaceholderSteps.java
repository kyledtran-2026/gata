package local.kdt.gata.ingestion.step;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Handlers for steps that are not built yet, so runs can pass through to completion.
 * Phase 2 replaces 30 to 70 with real handlers; remove each bean as its handler is added.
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

    @Bean StepHandler dataExtractionStep() { return new NoOpStep(30); }
    @Bean StepHandler tableExtractionStep() { return new NoOpStep(40); }
    @Bean StepHandler dataEnrichmentStep() { return new NoOpStep(50); }
    @Bean StepHandler hypotheticalQuestionsStep() { return new NoOpStep(60); }
    @Bean StepHandler embeddingStep() { return new NoOpStep(70); }

    /**
     * Office-to-PDF conversion (step 15) waits on the MinerU format test (work package P1-9).
     * Until then a .doc or .docx run fails here with a clear message instead of in MinerU.
     */
    @Bean
    StepHandler convertStep() {
        return new StepHandler() {
            @Override
            public int stepId() {
                return 15;
            }

            @Override
            public StepResult execute(RunContext context) {
                return StepResult.fail("Office conversion (step 15) is not implemented yet. If MinerU reads ."
                        + context.fileExt() + " directly, remove step 15 from its step list.");
            }
        };
    }

    /** Step 100. The worker marks the run complete and sets the document's active run when this returns. */
    @Bean
    StepHandler completedStep() {
        return new NoOpStep(100);
    }
}
