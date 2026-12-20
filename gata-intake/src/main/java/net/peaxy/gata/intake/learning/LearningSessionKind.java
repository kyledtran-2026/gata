package net.peaxy.gata.intake.learning;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** What a learning session learns: gata_learning_sessions.kind. Extraction profiles first; question profiles may follow. */
@Catalogued(name = "learningSessionKind", description = "What a learning session learns.",
        columns = "gata_learning_sessions.kind")
public enum LearningSessionKind implements CodedValue {

    EXTRACTION_PROFILE("Extraction profile",
            "Chooses or writes the extraction profiles that structure the project's documents.");

    private final String label;
    private final String description;

    LearningSessionKind(String label, String description) {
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
