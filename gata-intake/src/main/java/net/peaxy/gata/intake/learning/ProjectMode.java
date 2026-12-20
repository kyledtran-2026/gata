package net.peaxy.gata.intake.learning;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** A project's mode, derived from its open learning session and never stored. */
@Catalogued(name = "projectMode", description = "Whether a project is learning its extraction profiles.")
public enum ProjectMode implements CodedValue {

    ACTIVE("Active",
            "Documents run through the whole pipeline."),
    LEARNING("Learning",
            "A learning session is open: new uploads stop after parsing and become samples.");

    private final String label;
    private final String description;

    ProjectMode(String label, String description) {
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
