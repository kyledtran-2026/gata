package net.peaxy.gata.intake.search;

import java.util.Map;

/**
 * One mode's scores over a question set.
 *
 * @param hitRate fraction of questions with a relevant chunk at or above each cutoff ("@5")
 * @param mrr     mean of 1 / rank of the first relevant chunk, 0 for a question with none in the top k
 * @param missed  questions with no relevant chunk in the top k
 */
public record ModeSummary(int questions, Map<String, Double> hitRate, double mrr, int missed) {
}
