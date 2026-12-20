package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.learning.SampleGrouper.Candidate;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SampleFeaturesTest {

    private static final UUID DOC = UUID.nameUUIDFromBytes("doc".getBytes());
    private static final UUID MIL_STD = UUID.nameUUIDFromBytes("mil-std".getBytes());
    private static final UUID GENERIC = UUID.nameUUIDFromBytes("generic".getBytes());
    private static final UUID MANUAL = UUID.nameUUIDFromBytes("manual".getBytes());

    private static Map<UUID, Double> scores(double milStd, double generic, double manual) {
        Map<UUID, Double> scores = new LinkedHashMap<>();
        scores.put(MIL_STD, milStd);
        scores.put(GENERIC, generic);
        scores.put(MANUAL, manual);
        return scores;
    }

    @Test
    void theBestProfileItsLeadAndTheFeatures() {
        Candidate c = SampleFeatures.candidate(DOC, scores(0.8, 0.45, 0.3), true, false, 2.5, 4);

        assertEquals(MIL_STD, c.bestProfileId());
        assertEquals(0.8, c.bestScore(), 1e-9);
        assertEquals(0.35, c.margin(), 1e-9);
        assertEquals(2.5, c.headingsPerPage(), 1e-9);
        assertEquals(4, (int) c.pin());
        assertEquals(Map.of("profile:" + MIL_STD, 0.8, "profile:" + GENERIC, 0.45, "profile:" + MANUAL, 0.3,
                "best:" + MIL_STD, 1.0, "pageLabels", SampleFeatures.STRUCTURE_WEIGHT), c.features());
    }

    @Test
    void aTieSharesTheBestFeatureAndHasNoLead() {
        Candidate c = SampleFeatures.candidate(DOC, scores(0.6, 0.6, 0.3), false, false, 1, null);

        assertEquals(MIL_STD, c.bestProfileId(), "the profile listed first");
        assertEquals(0, c.margin(), 1e-9);
        assertEquals(0.5, (double) c.features().get("best:" + MIL_STD), 1e-9);
        assertEquals(0.5, (double) c.features().get("best:" + GENERIC), 1e-9);
    }

    @Test
    void oneProfileLeadsByItsWholeScoreAndNoneMeansNoBest() {
        assertEquals(1.0, SampleFeatures.candidate(DOC, Map.of(GENERIC, 0.4), false, false, 1, null).margin(), 1e-9);

        Candidate none = SampleFeatures.candidate(DOC, Map.of(), false, false, 0, null);
        assertNull(none.bestProfileId());
        assertTrue(none.features().isEmpty());
    }

    @Test
    void theBestProfileSeparatesFamiliesThatScoresAloneWouldJoin() {
        Map<String, Double> main = SampleFeatures.candidate(DOC, scores(0.80, 0.45, 0.30), true, true, 3, null).features();
        Map<String, Double> appendix = SampleFeatures.candidate(DOC, scores(0.40, 0.78, 0.35), true, true, 2, null).features();
        Map<String, Double> mainAgain = SampleFeatures.candidate(DOC, scores(0.75, 0.50, 0.32), true, true, 3, null).features();

        double scoresOnly = SampleGrouper.distance(
                Map.of("a", 0.80, "b", 0.45, "c", 0.30), Map.of("a", 0.40, "b", 0.78, "c", 0.35));
        assertTrue(scoresOnly < 0.5, "scores alone: " + scoresOnly);
        assertTrue(SampleGrouper.distance(main, appendix) > 0.5, "with the best profile: " + SampleGrouper.distance(main, appendix));
        assertTrue(SampleGrouper.distance(main, mainAgain) < 0.1, "same family: " + SampleGrouper.distance(main, mainAgain));
    }
}
