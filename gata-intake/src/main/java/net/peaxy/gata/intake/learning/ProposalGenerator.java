package net.peaxy.gata.intake.learning;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** Where a proposal's profile comes from: gata_learning_proposals.generator. */
@Catalogued(name = "proposalGenerator", description = "Where a learning proposal's profile comes from.",
        columns = "gata_learning_proposals.generator")
public enum ProposalGenerator implements CodedValue {

    EXISTING("Existing profile",
            "The best-scoring profile the customer may already use."),
    DETERMINISTIC("Deterministic induction",
            "Rules induced from the samples' heading shapes and tuned against the score."),
    LLM("Chat model",
            "A profile written by the chat model, starting from the closest existing profile.");

    private final String label;
    private final String description;

    ProposalGenerator(String label, String description) {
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
