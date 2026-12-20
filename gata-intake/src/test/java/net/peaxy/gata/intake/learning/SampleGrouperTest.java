package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.learning.SampleGrouper.Candidate;
import net.peaxy.gata.intake.learning.SampleGrouper.Group;
import net.peaxy.gata.intake.learning.SampleGrouper.Grouping;
import net.peaxy.gata.intake.learning.SampleGrouper.Settings;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Synthetic samples scored by three profiles and turned into features by {@link SampleFeatures}, as
 * the analysis does. A "main" volume scores well with mil-std, an "appendix" with generic, and a
 * foldout scores low with every profile and has few sections per page.
 */
class SampleGrouperTest {

    private static final Settings SETTINGS = new Settings(0.5, 0.6, 3, 0.3, 0.2, 0.1);
    private static final UUID MIL_STD = UUID.nameUUIDFromBytes("mil-std".getBytes());
    private static final UUID GENERIC = UUID.nameUUIDFromBytes("generic".getBytes());
    private static final UUID MANUAL = UUID.nameUUIDFromBytes("manual".getBytes());

    private int next;

    private UUID id() {
        return UUID.nameUUIDFromBytes(("sample-" + next++).getBytes());
    }

    /** A sample from its scores under mil-std, generic and manual, built as the analysis builds it. */
    private Candidate sample(double milStd, double generic, double manual, double headingsPerPage,
                             @Nullable Integer pin) {
        Map<UUID, Double> scores = new LinkedHashMap<>();
        scores.put(MIL_STD, milStd);
        scores.put(GENERIC, generic);
        scores.put(MANUAL, manual);
        boolean structured = headingsPerPage >= 1;
        return SampleFeatures.candidate(id(), scores, structured, structured, headingsPerPage, pin);
    }

    private Candidate main() {
        return sample(0.80, 0.45, 0.30, 3.0, null);
    }

    private Candidate appendix() {
        return sample(0.40, 0.78, 0.35, 2.0, null);
    }

    private Candidate foldout() {
        return sample(0.15, 0.20, 0.10, 0.05, null);
    }

    private static List<UUID> ids(List<Candidate> candidates) {
        return candidates.stream().map(Candidate::documentId).toList();
    }

    @Test
    void twoFamiliesAreSplitAndTheLargerComesFirst() {
        List<Candidate> mains = List.of(main(), main(), main(), main());
        List<Candidate> appendices = List.of(appendix(), appendix(), appendix());
        List<Candidate> all = new ArrayList<>();
        all.add(appendices.get(0));
        all.addAll(mains);
        all.addAll(appendices.subList(1, 3));

        Grouping grouping = SampleGrouper.group(all, SETTINGS);

        assertEquals(2, grouping.groups().size());
        Group first = grouping.groups().get(0);
        Group second = grouping.groups().get(1);
        assertEquals(1, first.groupNo());
        assertEquals(ids(mains), first.documents());
        assertEquals(ids(appendices), second.documents());
        assertFalse(first.small());
        assertFalse(second.small());
        assertTrue(grouping.noStructure().isEmpty());
    }

    @Test
    void aSampleWithoutStructureIsLeftOut() {
        Candidate foldout = foldout();
        Grouping grouping = SampleGrouper.group(List.of(main(), foldout, main(), main()), SETTINGS);

        assertEquals(List.of(foldout.documentId()), grouping.noStructure());
        assertEquals(1, grouping.groups().size());
        assertEquals(3, grouping.groups().getFirst().documents().size());
    }

    @Test
    void aLowScoreWithManyHeadingsIsStillStructure() {
        // A manual with plenty of headings that no profile yet numbers: worth learning from.
        Candidate unnumbered = sample(0.20, 0.25, 0.22, 1.5, null);

        assertTrue(SampleGrouper.group(List.of(unnumbered), SETTINGS).noStructure().isEmpty());
    }

    @Test
    void aSmallGroupJoinsItsNearestGroupWhenNearEnough() {
        // Between the two families but nearer the main volumes: too far to cluster, near enough to join.
        Candidate odd = sample(0.70, 0.60, 0.20, 2.0, null);
        List<Candidate> mains = List.of(main(), main(), main());
        List<Candidate> all = new ArrayList<>(mains);
        all.add(odd);

        Grouping grouping = SampleGrouper.group(all, new Settings(0.05, 0.75, 3, 0.3, 0.2, 1.0));

        assertEquals(1, grouping.groups().size());
        assertEquals(4, grouping.groups().getFirst().documents().size());
    }

    @Test
    void aSmallGroupOfAnotherFamilyIsKeptEvenWhenNear() {
        // Two profiles only: a lone appendix comes within the small-group distance of the main
        // volumes, but its best profile is another, so it is another family.
        Map<UUID, Double> mainScores = new LinkedHashMap<>();
        mainScores.put(GENERIC, 0.45);
        mainScores.put(MIL_STD, 0.80);
        Map<UUID, Double> appendixScores = new LinkedHashMap<>();
        appendixScores.put(GENERIC, 0.78);
        appendixScores.put(MIL_STD, 0.40);
        List<Candidate> mains = List.of(
                SampleFeatures.candidate(id(), mainScores, true, true, 3, null),
                SampleFeatures.candidate(id(), mainScores, true, true, 3, null),
                SampleFeatures.candidate(id(), mainScores, true, true, 3, null));
        Candidate appendix = SampleFeatures.candidate(id(), appendixScores, true, true, 2, null);
        List<Candidate> all = new ArrayList<>(mains);
        all.add(appendix);
        assertTrue(SampleGrouper.distance(mains.getFirst().features(), appendix.features()) < SETTINGS.smallGroupDistance(),
                "near enough by distance alone");

        Grouping grouping = SampleGrouper.group(all, SETTINGS);

        assertEquals(2, grouping.groups().size());
        assertEquals(List.of(appendix.documentId()), grouping.groups().get(1).documents());
        assertTrue(grouping.groups().get(1).small());
    }

    @Test
    void aSmallGroupFarFromEveryOtherIsKeptAndFlagged() {
        Candidate alone = sample(0.05, 0.05, 0.90, 4.0, null);
        Grouping grouping = SampleGrouper.group(List.of(main(), main(), main(), alone), SETTINGS);

        assertEquals(2, grouping.groups().size());
        Group last = grouping.groups().get(1);
        assertEquals(List.of(alone.documentId()), last.documents());
        assertTrue(last.small());
        assertFalse(grouping.groups().get(0).small());
    }

    @Test
    void theSameClearBestProfileGroupsSamplesThatAreOtherwiseFar() {
        // Both clearly best with mil-std, but far apart on the other profiles' scores.
        Candidate a = new Candidate(id(), Map.of("profile:mil-std", 0.9, "x", 1.0), MIL_STD, 0.9, 0.5, 3.0, null);
        Candidate b = new Candidate(id(), Map.of("profile:mil-std", 0.9, "y", 1.0), MIL_STD, 0.9, 0.5, 3.0, null);

        assertTrue(SampleGrouper.distance(a.features(), b.features()) > SETTINGS.groupDistance());
        assertEquals(1, SampleGrouper.group(List.of(a, b), SETTINGS).groups().size());
    }

    @Test
    void aCloseCallIsNotAClearCase() {
        Candidate a = new Candidate(id(), Map.of("x", 1.0), MIL_STD, 0.6, 0.02, 3.0, null);
        Candidate b = new Candidate(id(), Map.of("y", 1.0), MIL_STD, 0.6, 0.02, 3.0, null);

        assertEquals(2, SampleGrouper.group(List.of(a, b), SETTINGS).groups().size());
    }

    @Test
    void samplesWithTheSamePinStayTogetherAndDifferentPinsApart() {
        Candidate main = sample(0.80, 0.45, 0.30, 3.0, 1);
        Candidate appendix = sample(0.40, 0.78, 0.35, 2.0, 1);
        Candidate otherMain = sample(0.80, 0.45, 0.30, 3.0, 2);

        Grouping grouping = SampleGrouper.group(List.of(main, appendix, otherMain), SETTINGS);

        assertEquals(2, grouping.groups().size());
        assertEquals(List.of(main.documentId(), appendix.documentId()), grouping.groups().get(0).documents());
        assertEquals(List.of(otherMain.documentId()), grouping.groups().get(1).documents(),
                "identical to the first main volume, but pinned elsewhere");
    }

    @Test
    void aPinnedSampleIsNeverLeftOut() {
        Candidate pinnedFoldout = sample(0.15, 0.20, 0.10, 0.05, 3);

        Grouping grouping = SampleGrouper.group(List.of(pinnedFoldout), SETTINGS);

        assertTrue(grouping.noStructure().isEmpty());
        assertEquals(List.of(pinnedFoldout.documentId()), grouping.groups().getFirst().documents());
    }

    @Test
    void theSameInputGivesTheSameGroups() {
        List<Candidate> all = List.of(main(), appendix(), main(), appendix(), main(), appendix(), foldout());

        assertEquals(SampleGrouper.group(all, SETTINGS), SampleGrouper.group(all, SETTINGS));
    }

    @Test
    void distanceIsWeightedJaccard() {
        assertEquals(0.0, SampleGrouper.distance(Map.of("a", 0.5), Map.of("a", 0.5)), 1e-9);
        assertEquals(1.0, SampleGrouper.distance(Map.of("a", 1.0), Map.of("b", 1.0)), 1e-9);
        // min 0.4 + 0.2 = 0.6, max 0.8 + 0.4 = 1.2
        assertEquals(0.5, SampleGrouper.distance(Map.of("a", 0.8, "b", 0.2), Map.of("a", 0.4, "b", 0.4)), 1e-9);
        assertEquals(0.0, SampleGrouper.distance(Map.of(), Map.of()), 1e-9);
    }

    @Test
    void badInputIsRefused() {
        Candidate a = main();
        assertThrows(IllegalArgumentException.class, () -> SampleGrouper.group(List.of(a, a), SETTINGS));
        assertThrows(IllegalArgumentException.class,
                () -> new Candidate(id(), Map.of("x", -0.1), null, 0, 1, 1, null));
        assertThrows(IllegalArgumentException.class,
                () -> new Candidate(id(), Map.of("x", Double.NaN), null, 0, 1, 1, null));
    }
}
