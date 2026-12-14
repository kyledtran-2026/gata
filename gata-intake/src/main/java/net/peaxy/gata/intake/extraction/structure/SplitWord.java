package net.peaxy.gata.intake.extraction.structure;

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

    public enum Decision {
        /** A word broken at a line end: the hyphen is removed. */
        JOIN,
        /** A hyphenated word of the document's own: left as printed. */
        KEEP,
        /** The document alone cannot tell: left as printed, for a later decision. */
        UNDECIDED
    }

    public enum Rule {
        /** The joined word appears elsewhere at least as often as the hyphenated form. JOIN. */
        VOCABULARY,
        /** The joined word appears, but the hyphenated form is more common: the author's spelling. KEEP. */
        HYPHENATED_MORE_COMMON,
        /** The joined word never appears and the hyphenated form recurs: a compound ("TIE-DOWN"). KEEP. */
        RECURRING_COMPOUND,
        /**
         * The first part is a prefix that also forms real hyphenated words ("re-cover" is not
         * "recover"), so vocabulary alone does not decide. UNDECIDED.
         */
        PREFIX,
        /** Neither the joined word nor more than a few hyphenated occurrences. UNDECIDED. */
        UNSEEN,
        /**
         * The project has a decision for the form (gata_split_word_decisions), by the chat model or a
         * reviewer; it takes precedence over the rules above. JOIN or KEEP.
         */
        DECIDED
    }

    public String key() {
        return TextRepair.key(form);
    }
}
