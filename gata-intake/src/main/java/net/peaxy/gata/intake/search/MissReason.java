package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import org.jspecify.annotations.Nullable;

/**
 * Why an evaluation question is not answered in the first {@value #ANSWERED_TOP} results, in the
 * order retrieval works: was the right document found, was the right passage among the candidates,
 * was it ranked high enough. Each reason is mended somewhere else, so the counts say what to work on.
 */
@Catalogued(name = "missReason", description = "Why an evaluation question is not answered in the first results.")
public enum MissReason implements CodedValue {

    NONE("Answered",
            "A passage that answers is in the first 5 results."),
    RANKING("Ranked too low",
            "A passage that answers is among the candidates, below the first 5 results."),
    PASSAGE("Passage not found",
            "No candidate answers, but an expected document is in the first 10 results, or the question names none."),
    DOCUMENT("Wrong document",
            "No candidate answers, and no expected document is in the first 10 results.");

    /** Results in which an answer counts as found. */
    static final int ANSWERED_TOP = 5;
    /** Results in which a chunk of an expected document counts as having found the document. */
    static final int DOCUMENT_TOP = 10;

    private final String label;
    private final String description;

    MissReason(String label, String description) {
        this.label = label;
        this.description = description;
    }

    /**
     * The one reason that applies. The cutoffs are fixed rather than taken from the request's k, so
     * reports with different k count alike.
     *
     * @param candidateRank rank of the first answering chunk among all candidates; 0 when none answers
     * @param documentRank  rank of the first chunk of an expected document among all candidates, 0 when
     *                      there is none; null when the question names no document
     */
    static MissReason of(int candidateRank, @Nullable Integer documentRank) {
        if (candidateRank >= 1) {
            return candidateRank <= ANSWERED_TOP ? NONE : RANKING;
        }
        return documentRank == null || documentRank >= 1 && documentRank <= DOCUMENT_TOP ? PASSAGE : DOCUMENT;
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
