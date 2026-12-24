package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

import java.util.List;

/**
 * One clause of letter-spaced text and what {@link LetterSpacing} did with it. Clauses that needed
 * nothing are not reported.
 *
 * @param elementIndex the MinerU element the text came from; -1 for a section title, which has none
 * @param original     the clause as printed ("I n cold weathe r,")
 * @param repaired     the clause as stored in chunk text ("In cold weather,"), with its spans left as printed
 * @param outcome      what was done
 * @param spans        the spans left as printed: for AMBIGUOUS each span that reads as two or more sets
 *                     of words ("b e a t"); for UNRESOLVED also each run of pieces around a fragment no
 *                     word could be made of ("Pe te rb il t"); empty for REPAIRED and DECIDED
 * @param fragments    UNRESOLVED: the short pieces of the spans left as printed that are no word ("Pe",
 *                     "rb", "il"); empty otherwise
 */
public record SpacedClause(int elementIndex, String original, String repaired, Outcome outcome,
                           List<String> spans, List<String> fragments) {

    public SpacedClause {
        spans = List.copyOf(spans);
        fragments = List.copyOf(fragments);
        if (outcome.whole() != spans.isEmpty()) {
            throw new IllegalArgumentException("A REPAIRED or DECIDED clause, and only that, leaves no span as printed: "
                    + outcome);
        }
        if ((outcome == Outcome.UNRESOLVED) != !fragments.isEmpty()) {
            throw new IllegalArgumentException("An UNRESOLVED clause, and only that, has fragments: " + outcome);
        }
    }

    /** The same clause, with the element it was found in. */
    SpacedClause at(int element) {
        return new SpacedClause(element, original, repaired, outcome, spans, fragments);
    }

    /** What step 400 did with a letter-spaced clause (gata_run_spaced_clauses.outcome). */
    @Catalogued(name = "spacedClauseOutcome", description = "What step 400 did with a clause of letter-spaced text.",
            columns = "gata_run_spaced_clauses.outcome")
    public enum Outcome implements CodedValue {

        REPAIRED("Repaired",
                "Spaces inside words were removed; every piece became part of a word the word test knows."),
        AMBIGUOUS("Ambiguous",
                "Some span reads as two or more sets of words (\"b e a t\": beat, be at); those spans were left as printed and the rest repaired."),
        UNRESOLVED("Unresolved",
                "A piece could not become part of any known word: it and the pieces joined next to it were left as printed, the rest repaired. Often a name the project's words lack."),
        DECIDED("Decided",
                "The project's stored reading of the clause was used (a model's or a reviewer's): spaces removed only, the letters as printed.");

        private final String label;
        private final String description;

        Outcome(String label, String description) {
            this.label = label;
            this.description = description;
        }

        /** Whether no span is left as printed. */
        public boolean whole() {
            return this == REPAIRED || this == DECIDED;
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
}
