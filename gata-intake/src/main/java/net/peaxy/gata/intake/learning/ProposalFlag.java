package net.peaxy.gata.intake.learning;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** A warning on a proposal, stored in the array gata_learning_proposals.flags. The verifier reads only lists and equalities, so the array's <@ check in V1_13 is kept in step with this enum by hand. */
@Catalogued(name = "proposalFlag", description = "A warning on a learning proposal.")
public enum ProposalFlag implements CodedValue {

    UNVALIDATED("Not validated",
            "The group has no holdout samples, so the score was measured only on samples the generators saw."),
    SMALL_GROUP("Small group",
            "The group has fewer samples than gata.learning.min-group-size and no group was near enough to join."),
    NOT_BETTER("Not better",
            "A generated profile that does not beat the best existing profile by gata.learning.proposal-margin."),
    LOWER_AGREEMENT("Lower agreement",
            "The outline agrees less with the documents' page labels and contents than the best existing profile's does.");

    private final String label;
    private final String description;

    ProposalFlag(String label, String description) {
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
