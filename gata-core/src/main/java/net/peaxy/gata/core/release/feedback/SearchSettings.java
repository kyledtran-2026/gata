package net.peaxy.gata.core.release.feedback;

import net.peaxy.gata.core.search.SearchMode;

import java.util.Objects;

/**
 * How the answer's results were retrieved, so GATA-IN can replay the query with the same settings.
 *
 * @param questionWeight weight of the QUESTION list in fusion; 0 searches no questions
 * @param maxQuestions   questions per chunk searched
 * @param k              results retrieved
 */
public record SearchSettings(SearchMode mode, double questionWeight, int maxQuestions, int k) {

    public SearchSettings {
        Objects.requireNonNull(mode, "mode is required");
        if (!(questionWeight >= 0)) {
            throw new IllegalArgumentException("questionWeight must not be negative");
        }
        if (maxQuestions < 0 || k < 1) {
            throw new IllegalArgumentException("maxQuestions must be at least 0 and k at least 1");
        }
    }
}
