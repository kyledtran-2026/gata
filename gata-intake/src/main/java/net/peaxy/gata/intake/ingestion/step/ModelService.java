package net.peaxy.gata.intake.ingestion.step;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A service pipeline steps call, with the steps that need it. When a step finds its service down
 * ({@link StepResult.Paused}), the worker claims none of these steps until a probe finds the
 * service back.
 *
 * <p>The steps are named here rather than in the settings: which service a step calls is part of
 * the step's code, not of a deployment.
 */
public enum ModelService {

    /** MinerU, for parsing (step 200). */
    MINERU(Steps.PARSE_MINERU),
    /** The vision model: image descriptions (300) and table pages read again (310). */
    VISION(Steps.DESCRIBE_IMAGES, Steps.REREAD_TABLE_PAGES),
    /** The chat model: table descriptions (320), context lines (500), and questions (600). */
    CHAT(Steps.EXTRACT_TABLES, Steps.CONTEXT_LINES, Steps.QUESTIONS),
    /** The embedding server (700). */
    EMBEDDING(Steps.EMBED);

    private final Set<Integer> steps;

    ModelService(int... steps) {
        this.steps = Arrays.stream(steps).boxed().collect(Collectors.toUnmodifiableSet());
    }

    /** The steps that call this service. */
    public Set<Integer> steps() {
        return steps;
    }

    /** The service a step calls, if it calls one. */
    public static Optional<ModelService> of(int step) {
        return Arrays.stream(values()).filter(s -> s.steps.contains(step)).findFirst();
    }
}
