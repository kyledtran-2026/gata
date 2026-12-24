package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.spelling.SpellingVocabulary;
import net.peaxy.gata.intake.extraction.structure.TextRepairInputs;
import net.peaxy.gata.intake.extraction.structure.WordTest;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The text-repair inputs of one document: its project's split-word decisions, the word test
 * (spelling dictionary and project words) with the letter-spacing thresholds, and the project's
 * readings of letter-spaced clauses. Steps 310, 320 and 400 and the extraction preview build with
 * the same inputs, so every structure of a document carries the same text.
 *
 * <p>Read at every attempt, so a project word or decision added since the last run takes
 * effect at the next one. The document's own clean words are added by the repair itself, which
 * reads the document.
 */
@Component
@EnableConfigurationProperties(LetterSpacingProperties.class)
public class TextRepairInputSource {

    private final SplitWordDecisionRepository splitWordDecisions;
    private final ProjectWordRepository projectWords;
    private final SpellingVocabulary vocabulary;
    private final LetterSpacingProperties letterSpacing;
    private final SpacingDecisionRepository spacingDecisions;

    public TextRepairInputSource(SplitWordDecisionRepository splitWordDecisions, ProjectWordRepository projectWords,
                                 SpellingVocabulary vocabulary, LetterSpacingProperties letterSpacing,
                                 SpacingDecisionRepository spacingDecisions) {
        this.splitWordDecisions = splitWordDecisions;
        this.projectWords = projectWords;
        this.vocabulary = vocabulary;
        this.letterSpacing = letterSpacing;
        this.spacingDecisions = spacingDecisions;
    }

    public TextRepairInputs forDocument(UUID documentId) {
        WordTest test = letterSpacing.enabled()
                ? vocabulary.wordTest(Set.of(), projectWords.forDocument(documentId))
                : null;
        return new TextRepairInputs(splitWordDecisions.forDocument(documentId), test, letterSpacing.settings(),
                test == null ? Map.of() : spacingDecisions.forDocument(documentId));
    }

    /** For step details: whether the repair runs and which dictionary it uses. */
    public String describe() {
        return letterSpacing.enabled() ? vocabulary.location() : "off";
    }
}
