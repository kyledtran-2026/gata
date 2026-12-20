package net.peaxy.gata.intake.learning;

import java.time.Duration;

/** {@link LearningProperties} with the defaults of application.yaml, for tests without a Spring context. */
final class LearningTestProperties {

    private LearningTestProperties() {
    }

    static LearningProperties defaults() {
        return withMinSamples(10);
    }

    static LearningProperties withMinSamples(int minSamples) {
        return new LearningProperties(true, Duration.ofSeconds(10), Duration.ofMinutes(5), Duration.ofMinutes(1),
                minSamples, 50, 0.33, 3, 0.5, 0.6, 0.3, 0.2, 0.1, 0.05, 0.1, ProposalMethod.DETERMINISTIC,
                new LearningProperties.Induction(0.02, 300), new LearningProperties.Llm(3, 2, 150));
    }

}
