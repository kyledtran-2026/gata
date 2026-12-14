package net.peaxy.gata.core.release;

import net.peaxy.gata.core.search.SearchMode;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The manifest's {@code evaluation}: how GATA-IN's search scored the release's evaluation set,
 * the baseline GATA-CHAT compares its own retrieval with after loading.
 *
 * @param questions questions in {@code data/evaluation.ndjson}
 * @param baseline  one entry per setting of the evaluation grid
 */
public record Evaluation(int questions, List<Baseline> baseline) {

    public Evaluation {
        Require.positive(questions, "questions");
        baseline = Require.list(baseline);
        if (baseline.isEmpty()) {
            throw new IllegalArgumentException("An evaluation needs at least one baseline setting");
        }
    }

    /**
     * Scores of one setting.
     *
     * @param setting        the setting's name in GATA-IN's evaluation report, for example "HYBRID w0.9 q10"
     * @param questionWeight 0 searches no questions
     * @param maxQuestions   questions per chunk searched
     * @param k              results scored per question
     * @param hitRate        share of questions with a relevant chunk within the top n, keyed by n
     * @param mrr            mean reciprocal rank of the first relevant chunk, 0 when none in the top k
     * @param missed         questions with no relevant chunk in the top k
     */
    public record Baseline(String setting, SearchMode mode, double questionWeight, int maxQuestions, int k,
                           SortedMap<Integer, Double> hitRate, double mrr, int missed) {

        public Baseline {
            Require.text(setting, "setting");
            Require.nonNull(mode, "mode");
            if (!(questionWeight >= 0)) {
                throw new IllegalArgumentException("questionWeight must not be negative");
            }
            Require.nonNegative(maxQuestions, "maxQuestions");
            Require.positive(k, "k");
            hitRate = Collections.unmodifiableSortedMap(new TreeMap<>(Require.nonNull(hitRate, "hitRate")));
            for (Map.Entry<Integer, Double> e : hitRate.entrySet()) {
                Require.positive(e.getKey(), "hitRate rank");
                share(e.getValue(), "hitRate@" + e.getKey());
            }
            share(mrr, "mrr");
            Require.nonNegative(missed, "missed");
        }

        private static void share(Double value, String name) {
            if (value == null || !(value >= 0 && value <= 1)) {
                throw new IllegalArgumentException(name + " must be between 0 and 1, not " + value);
            }
        }
    }
}
