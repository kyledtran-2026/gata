package net.peaxy.gata.intake.learning;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** Where a proposal stands: gata_learning_proposals.status. */
@Catalogued(name = "proposalStatus", description = "Where a learning proposal stands.",
        columns = "gata_learning_proposals.status")
public enum ProposalStatus implements CodedValue {

    PROPOSED("Proposed",
            "Waiting for a person to review it."),
    ACCEPTED("Accepted",
            "Saved as a profile, or chosen when it is an existing profile."),
    REJECTED("Rejected",
            "Turned down by a person."),
    SUPERSEDED("Superseded",
            "A later analysis of the session replaced it.");

    private final String label;
    private final String description;

    ProposalStatus(String label, String description) {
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
