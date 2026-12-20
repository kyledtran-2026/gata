package net.peaxy.gata.intake.learning;

import java.time.Duration;

/**
 * {@link LearningProperties} with the defaults of application.yaml, for tests without a Spring
 * context. Public for the tests of the generator packages.
 */
public final class LearningTestProperties {

    private LearningTestProperties() {
    }

    public static LearningProperties defaults() {
        return of(10, 8);
    }

    public static LearningProperties withMinSamples(int minSamples) {
        return of(minSamples, 8);
    }

    /** Defaults, with the training samples a generator is given capped at {@code maxDocuments}. */
    public static LearningProperties withMaxDocuments(int maxDocuments) {
        return of(10, maxDocuments);
    }

    private static LearningProperties of(int minSamples, int maxDocuments) {
        return new LearningProperties(true, Duration.ofSeconds(10), Duration.ofMinutes(5), Duration.ofMinutes(1),
                minSamples, 50, 0.33, 3, 0.5, 0.6, 0.3, 0.2, 0.1, 0.05, 0.1, ProposalMethod.DETERMINISTIC,
                new LearningProperties.Induction(0.02, 300, maxDocuments), new LearningProperties.Llm(3, 2, 150, 8192),
                new LearningProperties.Fit(0.5, 50, 0.2, 10));
    }
}
