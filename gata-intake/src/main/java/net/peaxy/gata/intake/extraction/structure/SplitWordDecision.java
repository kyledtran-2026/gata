package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * A project's decision on a hyphenated word form (gata_split_word_decisions.decision): JOIN or KEEP.
 *
 * <p>Its own enum rather than {@link SplitWord.Decision}, which also has UNDECIDED: a project's
 * decision is what settles an undecided form, so it can never be undecided itself, and the column's
 * CHECK holds exactly these two. With this type the model's verdicts, a reviewer's request, and the
 * stored rows cannot carry UNDECIDED at all. {@link #decision()} gives the decision step 400
 * applies ({@link TextRepair#repair(Section, java.util.Map)}).
 */
@Catalogued(name = "projectSplitDecision",
        description = "A project's decision on a hyphenated word form, applied by step 400 to every document.",
        columns = "gata_split_word_decisions.decision")
public enum SplitWordDecision implements CodedValue {

    JOIN("Join",
            "Remove the hyphen wherever the form occurs in the project's documents."),
    KEEP("Keep",
            "Leave the form as printed in the project's documents.");

    private final String label;
    private final String description;

    SplitWordDecision(String label, String description) {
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

    /** The decision step 400 applies for this one. */
    public SplitWord.Decision decision() {
        return switch (this) {
            case JOIN -> SplitWord.Decision.JOIN;
            case KEEP -> SplitWord.Decision.KEEP;
        };
    }
}
