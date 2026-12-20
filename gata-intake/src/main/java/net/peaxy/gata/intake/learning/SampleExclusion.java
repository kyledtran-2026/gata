package net.peaxy.gata.intake.learning;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** Why a sample is left out: gata_learning_samples.excluded_reason. */
@Catalogued(name = "sampleExclusion", description = "Why a learning sample is left out.",
        columns = "gata_learning_samples.excluded_reason")
public enum SampleExclusion implements CodedValue {

    NO_STRUCTURE("No structure",
            "No profile finds headings to learn from, as in a foldout drawing volume."),
    PARSE_FAILED("Parsing failed",
            "The sample's parsing step failed, so there is no content to learn from."),
    IMAGE("Image",
            "An uploaded image has no parsing step and no headings."),
    EXCLUDED_BY_USER("Excluded",
            "Left out by a person.");

    private final String label;
    private final String description;

    SampleExclusion(String label, String description) {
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
