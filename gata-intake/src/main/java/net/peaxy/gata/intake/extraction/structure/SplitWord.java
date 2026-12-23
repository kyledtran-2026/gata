package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

import java.util.List;

/**
 * One hyphenated word form found in a document, and what {@link TextRepair} did with it.
 *
 * @param form           the form as first printed, with the hyphen ("STA-TOR"); occurrences that
 *                       differ only in case or in a space after the hyphen count as the same form
 * @param joined         the form without the hyphen, in the first occurrence's case ("STATOR")
 * @param decision       JOIN: every occurrence was replaced by {@code joined}; KEEP and UNDECIDED:
 *                       the text was left as printed
 * @param rule           why
 * @param occurrences    times the hyphenated form appears in the repaired text fields
 * @param joinedCount    times {@code joined} appears as a word anywhere in the document, table
 *                       cells included; the evidence for JOIN
 * @param elementIndexes MinerU elements whose text holds the form, ascending; a section title has no
 *                       element and adds none
 */
public record SplitWord(String form, String joined, Decision decision, Rule rule, int occurrences, int joinedCount,
                        List<Integer> elementIndexes) {

    public SplitWord {
        elementIndexes = List.copyOf(elementIndexes);
    }

    /**
     * What step 400 did with a form (gata_run_split_words.decision). A project's own decision holds
     * JOIN or KEEP only: {@link SplitWordDecision}.
     */
    @Catalogued(name = "splitDecision", description = "What step 400 did with a hyphenated word form.",
            columns = "gata_run_split_words.decision")
    public enum Decision implements CodedValue {

        JOIN("Join",
                "A word broken at a line end: the hyphen and the space after it are removed in chunk text."),
        KEEP("Keep",
                "A hyphenated word of the document's own: left as printed."),
        UNDECIDED("Undecided",
                "The document alone cannot tell: left as printed until the project decides the form.");

        private final String label;
        private final String description;

        Decision(String label, String description) {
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

    /** Why a form got its decision (gata_run_split_words.rule). */
    @Catalogued(name = "splitRule", description = "Why step 400 decided a hyphenated word form as it did.",
            columns = "gata_run_split_words.rule")
    public enum Rule implements CodedValue {

        VOCABULARY("Vocabulary",
                "The joined word appears in the document at least as often as the hyphenated form: JOIN."),
        HYPHENATED_MORE_COMMON("Hyphen more common",
                "The joined word appears, but less often than the hyphenated form: the author's spelling, KEEP."),
        SPELLED("Spelled",
                "The joined word never appears, but the spelling dictionary or the project knows it and not both parts: JOIN."),
        RECURRING_COMPOUND("Recurring compound",
                "The joined word never appears and the form recurs three or more times: a compound such as TIE-DOWN, KEEP."),
        PREFIX("Prefix",
                "The first part is a prefix such as re- or pre-, whose joined spelling may be another word: UNDECIDED."),
        UNSEEN("Unseen",
                "The form is rare and the joined word never appears: UNDECIDED."),
        DECIDED("Project decision",
                "The project's decision for the form, by the chat model or a reviewer, applied before the rules: JOIN or KEEP.");

        private final String label;
        private final String description;

        Rule(String label, String description) {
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

    public String key() {
        return TextRepair.key(form);
    }
}
