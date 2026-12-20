package net.peaxy.gata.intake.learning;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** What a sample is used for: gata_learning_samples.role, set by analysis. */
@Catalogued(name = "sampleRole", description = "What a learning sample is used for.",
        columns = "gata_learning_samples.role")
public enum SampleRole implements CodedValue {

    TRAIN("Training",
            "Generators see it and tune their rules on it."),
    HOLDOUT("Holdout",
            "Only scores proposals, so a rule tuned to the training samples is caught.");

    private final String label;
    private final String description;

    SampleRole(String label, String description) {
        this.label = label;
        this.description = description;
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
