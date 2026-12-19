package net.peaxy.gata.intake.ingestion.step;

import net.peaxy.gata.core.catalog.CodedValue;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * An outside service a pipeline step depends on. Which service a step calls is part of the step's
 * code, so each {@link Step} names its own ({@link Step#service()}) rather than configuration
 * mapping steps to services.
 */
public enum ModelService implements CodedValue {

    MINERU("MinerU", "The MinerU document parser."),
    VISION("Vision model", "The vision model that describes images and reads table pages."),
    CHAT("Chat model", "The chat model that describes tables and writes context lines and questions."),
    EMBEDDING("Embedding model", "The embedding model that turns chunks and questions into vectors.");

    private final String label;
    private final String description;

    ModelService(String label, String description) {
        this.label = label;
        this.description = description;
    }

    /** The steps that call this service, in pipeline order. */
    public List<Step> steps() {
        return Arrays.stream(Step.values()).filter(step -> step.service() == this).toList();
    }

    /**
     * The service the step with this id calls, for code that holds a step id read from the
     * database (a run's current or claim step). Empty for a step that calls none, and for an id
     * that is no step.
     */
    public static Optional<ModelService> of(int stepId) {
        // Optional.map turns the null service of a step that calls none into empty.
        return Step.find(stepId).map(Step::service);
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
