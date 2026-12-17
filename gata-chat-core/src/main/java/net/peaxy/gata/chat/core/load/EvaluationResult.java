package net.peaxy.gata.chat.core.load;

import net.peaxy.gata.core.release.Evaluation;

import java.util.Collections;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * How this install scored a release's evaluation set, next to what GATA-Intake scored.
 *
 * @param questions questions asked
 * @param margin    the drop below the baseline that still counts as equal
 * @param scores    one per baseline setting, in the manifest's order
 */
public record EvaluationResult(int questions, double margin, List<Score> scores) {

    public EvaluationResult {
        scores = List.copyOf(scores);
    }

    /** What fell more than the margin below the baseline, one sentence each; empty when the release ranks as it should. */
    public List<String> warnings() {
        return scores.stream().flatMap(s -> s.warnings().stream()).toList();
    }

    /**
     * The scores of one setting. They have the meaning of {@link Evaluation.Baseline}.
     *
     * @param warnings the metrics that fell too far, as sentences
     */
    public record Score(Evaluation.Baseline baseline, SortedMap<Integer, Double> hitRate, double mrr, int missed,
                        List<String> warnings) {

        public Score {
            hitRate = Collections.unmodifiableSortedMap(new TreeMap<>(hitRate));
            warnings = List.copyOf(warnings);
        }
    }
}
