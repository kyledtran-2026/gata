package net.peaxy.gata.intake.learning;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** How new profiles are proposed: gata_learning_sessions.method. BOTH runs the two generators on the same samples and split. */
@Catalogued(name = "proposalMethod", description = "How a learning session proposes new extraction profiles.",
        columns = "gata_learning_sessions.method")
public enum ProposalMethod implements CodedValue {

    DETERMINISTIC("Deterministic induction",
            "Rules induced from the samples' heading shapes and tuned against the score."),
    LLM("Chat model",
            "A profile written by the chat model, starting from the closest existing profile."),
    BOTH("Both",
            "Both generators on the same samples, compared in the report.");

    private final String label;
    private final String description;

    ProposalMethod(String label, String description) {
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
