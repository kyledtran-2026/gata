package net.peaxy.gata.intake.learning;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** Where a sample's parsing stands, derived from its run; returned by the session API, never stored. */
@Catalogued(name = "sampleState", description = "Where a learning sample's parsing stands.")
public enum SampleState implements CodedValue {

    WAITING("Waiting",
            "Uploaded; parsing has not finished."),
    PARSED("Parsed",
            "Parsing finished; the sample can be analyzed."),
    FAILED("Failed",
            "Parsing failed, or the run is gone."),
    EXCLUDED("Excluded",
            "Left out of analysis; the exclusion reason says why.");

    private final String label;
    private final String description;

    SampleState(String label, String description) {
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
