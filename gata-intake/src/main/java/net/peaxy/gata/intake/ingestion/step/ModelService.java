package net.peaxy.gata.intake.ingestion.step;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

import java.util.Arrays;
import java.util.List;

/**
 * An outside service a pipeline step depends on. Which service a step calls is part of the step's
 * code, so each {@link Step} names its own ({@link Step#service()}) rather than configuration
 * mapping steps to services.
 *
 * <p>Stored by name in {@code gata_service_status.service} while the service is paused, and in
 * {@code gata_service_pauses.service} for each pause that ended.
 */
@Catalogued(name = "modelService", description = "An outside service pipeline steps depend on, which can be paused.",
        columns = {"gata_service_status.service", "gata_service_pauses.service"})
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
