package net.peaxy.gata.intake.learning;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What {@link SampleGrouper} compares samples by, built from how every profile scored a sample.
 *
 * <ul>
 * <li>{@code profile:<id>}: the profile's score. Documents of one family score alike under every
 *     profile.</li>
 * <li>{@code best:<id>}: 1 for the profile that scored best, shared among profiles that tie. Scores
 *     alone are a weak signal, because every profile gives most documents a moderate score: a main
 *     volume (0.80, 0.45, 0.30) and an appendix (0.40, 0.78, 0.35) are only 0.46 apart on scores.
 *     The best profile is what a person would group by first, and it moves the two to 0.63.</li>
 * <li>{@code pageLabels} and {@code contents}: {@link #STRUCTURE_WEIGHT} when the sample's best
 *     structure has enough chapter-page labels or contents entries to measure. Families tend to share
 *     both; the weight is half, so they separate without outweighing the scores.</li>
 * </ul>
 *
 * Stage 6 adds the numbering templates that cover a sample.
 */
public final class SampleFeatures {

    /** Weight of the page-label and contents features. */
    static final double STRUCTURE_WEIGHT = 0.5;

    private SampleFeatures() {
    }

    /**
     * A grouping candidate from a sample's scores.
     *
     * @param scores          every profile's score, in the resolver's order, so a tie names the profile listed first
     * @param pageLabels      the best structure has enough chapter-page labels to measure agreement
     * @param contents        the best structure has enough contents entries to measure agreement
     * @param headingsPerPage sections the best profile found, per page
     * @param pin             a person's group label; null when analysis decides
     */
    public static SampleGrouper.Candidate candidate(UUID documentId, Map<UUID, Double> scores, boolean pageLabels,
                                                    boolean contents, double headingsPerPage, @Nullable Integer pin) {
        if (scores.isEmpty()) {
            return new SampleGrouper.Candidate(documentId, Map.of(), null, 0, 0, headingsPerPage, pin);
        }
        double best = scores.values().stream().mapToDouble(Double::doubleValue).max().orElseThrow();
        List<UUID> top = new ArrayList<>();
        double second = 0;
        boolean hasSecond = false;
        for (Map.Entry<UUID, Double> e : scores.entrySet()) {
            if (e.getValue() == best) {
                top.add(e.getKey());
            } else {
                second = hasSecond ? Math.max(second, e.getValue()) : e.getValue();
                hasSecond = true;
            }
        }
        // A tie for best is a margin of 0; a single profile leads by its whole score.
        double margin = top.size() > 1 ? 0 : hasSecond ? best - second : 1;
        Map<String, Double> features = new LinkedHashMap<>();
        scores.forEach((id, score) -> features.put("profile:" + id, Math.max(0, score)));
        top.forEach(id -> features.put("best:" + id, 1.0 / top.size()));
        if (pageLabels) {
            features.put("pageLabels", STRUCTURE_WEIGHT);
        }
        if (contents) {
            features.put("contents", STRUCTURE_WEIGHT);
        }
        return new SampleGrouper.Candidate(documentId, features, top.getFirst(), best, margin, headingsPerPage, pin);
    }
}
