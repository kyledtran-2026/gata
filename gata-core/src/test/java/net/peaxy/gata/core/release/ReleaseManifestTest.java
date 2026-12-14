package net.peaxy.gata.core.release;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReleaseManifestTest {

    private static final List<ReleaseManifest.Excluded> ONE_EXCLUDED = List.of(new ReleaseManifest.Excluded(
            ReleaseFixtures.DOCUMENT, "Draft wiring diagram", ExclusionReason.NOT_EMBEDDED));

    @Test
    void anIncompleteReleaseIsAllowedOutsideProduction() {
        assertDoesNotThrow(() -> ReleaseFixtures.manifest(Channel.QA, ONE_EXCLUDED));
        assertDoesNotThrow(() -> ReleaseFixtures.manifest(Channel.VALIDATION, ONE_EXCLUDED));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ReleaseFixtures.manifest(Channel.PRODUCTION, ONE_EXCLUDED));
        assertTrue(e.getMessage().contains("must be complete"));
    }

    @Test
    void completeMustAgreeWithTheExclusions() {
        ReleaseManifest m = ReleaseFixtures.manifest(Channel.QA, ONE_EXCLUDED);
        assertThrows(IllegalArgumentException.class, () -> copy(m, true, m.excluded(), m.name(), m.sequence(), m.files()));
        ReleaseManifest c = ReleaseFixtures.manifest();
        assertThrows(IllegalArgumentException.class, () -> copy(c, false, List.of(), c.name(), c.sequence(), c.files()));
    }

    @Test
    void nameMustMatchSequenceAndOwners() {
        ReleaseManifest m = ReleaseFixtures.manifest();
        assertThrows(IllegalArgumentException.class, () -> copy(m, true, List.of(), m.name(), 15, m.files()));
        assertThrows(IllegalArgumentException.class, () -> copy(m, true, List.of(),
                new ReleaseName("other-0194f2c3", "manuals-0194f2c3", 14), 14, m.files()));
    }

    @Test
    void listsEachEntryOnceAndNeverTheManifestItself() {
        ReleaseManifest m = ReleaseFixtures.manifest();
        String sha = ReleaseFixtures.SHA;
        assertThrows(IllegalArgumentException.class, () -> copy(m, true, List.of(), m.name(), 14,
                List.of(new ReleaseManifest.FileEntry(PackagePaths.CHUNKS, 1, sha),
                        new ReleaseManifest.FileEntry(PackagePaths.CHUNKS, 1, sha))));
        assertThrows(IllegalArgumentException.class, () -> copy(m, true, List.of(), m.name(), 14,
                List.of(new ReleaseManifest.FileEntry(PackagePaths.SIGNATURE, 1, sha))));
        assertThrows(IllegalArgumentException.class, () -> new ReleaseManifest.FileEntry("../x", 1, sha));
    }

    @Test
    void refusesAnotherFormat() {
        ReleaseManifest m = ReleaseFixtures.manifest();
        assertThrows(IllegalArgumentException.class, () -> new ReleaseManifest(ReleaseFormat.FEEDBACK, m.formatVersion(),
                m.releaseId(), m.name(), m.sequence(), m.channel(), m.complete(), m.createdAt(), m.producer(),
                m.customer(), m.project(), m.embeddingSpace(), m.counts(), m.excluded(), m.evaluation(), m.feedback(),
                m.files()));
    }

    @Test
    void findsAnEntry() {
        assertEquals(512, ReleaseFixtures.manifest().file(PackagePaths.CHUNKS).orElseThrow().size());
        assertTrue(ReleaseFixtures.manifest().file(PackagePaths.QUESTIONS).isEmpty());
    }

    @Test
    void feedbackScaleIsARange() {
        assertTrue(ReleaseManifest.FeedbackScale.DEFAULT.contains(5));
        assertTrue(!ReleaseManifest.FeedbackScale.DEFAULT.contains(0));
        assertThrows(IllegalArgumentException.class, () -> new ReleaseManifest.FeedbackScale(3, 3));
    }

    private static ReleaseManifest copy(ReleaseManifest m, boolean complete, List<ReleaseManifest.Excluded> excluded,
                                        ReleaseName name, int sequence, List<ReleaseManifest.FileEntry> files) {
        return new ReleaseManifest(m.format(), m.formatVersion(), m.releaseId(), name, sequence, m.channel(), complete,
                m.createdAt(), m.producer(), m.customer(), m.project(), m.embeddingSpace(), m.counts(), excluded,
                m.evaluation(), m.feedback(), files);
    }
}
