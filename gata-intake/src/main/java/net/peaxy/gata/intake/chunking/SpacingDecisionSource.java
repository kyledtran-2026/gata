package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** Who stored a reading of a letter-spaced clause (gata_spacing_decisions.source). */
@Catalogued(name = "spacingDecisionSource", description = "Who stored a project's reading of a letter-spaced clause.",
        columns = "gata_spacing_decisions.source")
public enum SpacingDecisionSource implements CodedValue {

    MODEL("Model", "The chat model's reading, asked by POST .../spaced-clauses/decide; checked to change only spaces."),
    REVIEWER("Reviewer", "A person's reading; replaces a model's.");

    private final String label;
    private final String description;

    SpacingDecisionSource(String label, String description) {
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
