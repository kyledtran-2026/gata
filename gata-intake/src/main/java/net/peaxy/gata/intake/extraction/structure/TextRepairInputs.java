package net.peaxy.gata.intake.extraction.structure;

import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * What the text repairs of {@link StructureBuilder#build} need from outside the document.
 *
 * @param splitWordDecisions the project's JOIN or KEEP per hyphenated form key ("hydrau-lic"),
 *                           applied by {@link TextRepair} ahead of its vocabulary rules
 * @param wordTest           the spelling dictionary and the project's words for
 *                           {@link LetterSpacingRepair}; null leaves letter-spaced text as printed
 *                           (the repair is switched off, or the caller has no dictionary)
 * @param letterSpacing      the letter-spacing repair's thresholds
 * @param spacingDecisions   the project's readings of letter-spaced clauses, by
 *                           {@link LetterSpacing#clauseKey}, applied before the repair's own readings
 */
public record TextRepairInputs(Map<String, SplitWord.Decision> splitWordDecisions, @Nullable WordTest wordTest,
                               LetterSpacing.Settings letterSpacing, Map<String, String> spacingDecisions) {

    /** No project decisions and no letter-spacing repair: the document's vocabulary alone. */
    public static final TextRepairInputs NONE = new TextRepairInputs(Map.of(), null, LetterSpacing.Settings.DEFAULTS);

    public TextRepairInputs {
        splitWordDecisions = Map.copyOf(splitWordDecisions);
        spacingDecisions = Map.copyOf(spacingDecisions);
    }

    /** Without spacing decisions. */
    public TextRepairInputs(Map<String, SplitWord.Decision> splitWordDecisions, @Nullable WordTest wordTest,
                            LetterSpacing.Settings letterSpacing) {
        this(splitWordDecisions, wordTest, letterSpacing, Map.of());
    }

    /** The project's split-word decisions only. */
    public static TextRepairInputs of(Map<String, SplitWord.Decision> splitWordDecisions) {
        return new TextRepairInputs(splitWordDecisions, null, LetterSpacing.Settings.DEFAULTS);
    }
}
