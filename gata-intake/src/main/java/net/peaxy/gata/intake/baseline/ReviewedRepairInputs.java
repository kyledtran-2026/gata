package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.intake.chunking.TextRepairInputSource;
import net.peaxy.gata.intake.extraction.structure.TextRepairInputs;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/**
 * Step 400's text-repair inputs for a document without the chat model's part: the same dictionary,
 * project words and thresholds, and of the project's split-word and spacing decisions only those a
 * reviewer made. A reviewer's decision that replaced a model's counts as the reviewer's.
 */
@Component
public class ReviewedRepairInputs {

    private final TextRepairInputSource inputs;
    private final ReviewerDecisionRepository decisions;

    public ReviewedRepairInputs(TextRepairInputSource inputs, ReviewerDecisionRepository decisions) {
        this.inputs = inputs;
        this.decisions = decisions;
    }

    public TextRepairInputs forDocument(UUID documentId) {
        TextRepairInputs live = inputs.forDocument(documentId);
        // Without a word test the letter-spacing repair is off, and the live inputs carry no readings either.
        return new TextRepairInputs(decisions.splitWords(documentId), live.wordTest(), live.letterSpacing(),
                live.wordTest() == null ? Map.of() : decisions.spacedClauses(documentId));
    }
}
