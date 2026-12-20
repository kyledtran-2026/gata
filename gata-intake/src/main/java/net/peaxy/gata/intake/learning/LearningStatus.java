package net.peaxy.gata.intake.learning;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** Where a learning session stands: gata_learning_sessions.status. While a session is open the project is in LEARNING mode. */
@Catalogued(name = "learningStatus", description = "Where a learning session stands.",
        columns = "gata_learning_sessions.status")
public enum LearningStatus implements CodedValue {

    COLLECTING("Collecting samples",
            "The hold is set; samples are uploaded and parsed."),
    ANALYZING("Analyzing",
            "A job groups the samples and makes proposals."),
    PROPOSED("Proposals ready",
            "Proposals are ready for review; analysis may run again."),
    APPLIED("Applied",
            "The chosen profiles are the project's candidates; the hold is cleared and the runs released."),
    CANCELLED("Cancelled",
            "The session ended without applying; the hold is cleared.");

    private final String label;
    private final String description;

    LearningStatus(String label, String description) {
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

    /** Whether the session still owns the project's hold point: COLLECTING, ANALYZING or PROPOSED. */
    public boolean open() {
        return this != APPLIED && this != CANCELLED;
    }
}
