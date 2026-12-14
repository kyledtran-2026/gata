package net.peaxy.gata.intake.source;

import net.peaxy.gata.intake.ingestion.model.DocumentStatus;
import net.peaxy.gata.intake.ingestion.model.RetireReason;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SyncPlanTest {

    private static final double SHARE = 0.2;
    private static final int ALWAYS = 2;

    @Test
    void retiresActiveDocumentsMissingFromTheListing() {
        SourceDocument a = active("a.pdf"), b = active("b.pdf"), c = active("c.pdf");
        List<SourceDocument> docs = List.of(a, b, c, active("d.pdf"), active("e.pdf"), active("f.pdf"));
        SyncPlan plan = SyncPlan.retirements(docs, Set.of("b.pdf", "c.pdf", "d.pdf", "e.pdf", "f.pdf"), false, SHARE, ALWAYS);
        assertEquals(List.of(a.id()), plan.retire());
        assertEquals(0, plan.blocked());
        assertNull(plan.blockedReason());
    }

    @Test
    void leavesRetiredDocumentsAlone() {
        SourceDocument missing = retired("old.pdf", RetireReason.MISSING);
        SourceDocument manual = retired("manual.pdf", RetireReason.MANUAL);
        SyncPlan plan = SyncPlan.retirements(List.of(missing, manual, active("a.pdf")), Set.of("a.pdf"), false, SHARE, ALWAYS);
        assertTrue(plan.retire().isEmpty());
        assertNull(plan.blockedReason());
    }

    @Test
    void anEmptyListingIsBlockedWhateverTheCount() {
        SyncPlan plan = SyncPlan.retirements(List.of(active("a.pdf")), Set.of(), false, SHARE, ALWAYS);
        assertTrue(plan.retire().isEmpty());
        assertEquals(1, plan.blocked());
        assertNotNull(plan.blockedReason());
    }

    @Test
    void anEmptyListingOfAnEmptySourceIsFine() {
        SyncPlan plan = SyncPlan.retirements(List.of(retired("x.pdf", RetireReason.MANUAL)), Set.of(), false, SHARE, ALWAYS);
        assertTrue(plan.retire().isEmpty());
        assertNull(plan.blockedReason());
    }

    @Test
    void retirementsOverTheShareAreBlocked() {
        List<SourceDocument> docs = docs(10);
        // 3 of 10 missing: above 20 % and above the 2 always allowed.
        Set<String> listed = Set.of("d3.pdf", "d4.pdf", "d5.pdf", "d6.pdf", "d7.pdf", "d8.pdf", "d9.pdf");
        SyncPlan plan = SyncPlan.retirements(docs, listed, false, SHARE, ALWAYS);
        assertTrue(plan.retire().isEmpty());
        assertEquals(3, plan.blocked());
        assertTrue(plan.blockedReason().contains("3 of 10"), plan.blockedReason());
    }

    @Test
    void retirementsWithinTheAlwaysAllowedCountPassInASmallSource() {
        List<SourceDocument> docs = docs(3);
        // 2 of 3 is far over 20 %, but 2 retirements are always allowed.
        SyncPlan plan = SyncPlan.retirements(docs, Set.of("d2.pdf"), false, SHARE, ALWAYS);
        assertEquals(2, plan.retire().size());
        assertNull(plan.blockedReason());
    }

    @Test
    void allowAllLiftsEveryLimit() {
        List<SourceDocument> docs = docs(10);
        SyncPlan plan = SyncPlan.retirements(docs, Set.of(), true, SHARE, ALWAYS);
        assertEquals(10, plan.retire().size());
        assertEquals(0, plan.blocked());
    }

    @Test
    void wavesPutParentsBeforeChildren() {
        SourceRef page = ref("page", null), attachment = ref("att", "page"), nested = ref("nested", "att"),
                other = ref("other", null);
        List<List<SourceRef>> waves = SyncPlan.waves(List.of(nested, attachment, other, page));
        assertEquals(List.of(List.of(other, page), List.of(attachment), List.of(nested)), waves);
    }

    @Test
    void aParentOutsideTheListingOrACycleCountsAsTopLevel() {
        SourceRef orphan = ref("orphan", "gone"), a = ref("a", "b"), b = ref("b", "a");
        List<List<SourceRef>> waves = SyncPlan.waves(List.of(orphan, a, b));
        assertEquals(3, waves.stream().mapToInt(List::size).sum());
        assertTrue(waves.getFirst().contains(orphan));
    }

    // ---------------------------------------------------------------- helpers

    private static List<SourceDocument> docs(int n) {
        return java.util.stream.IntStream.range(0, n).mapToObj(i -> active("d" + i + ".pdf")).toList();
    }

    private static SourceDocument active(String externalId) {
        return new SourceDocument(UUID.randomUUID(), externalId, DocumentStatus.ACTIVE, null, null);
    }

    private static SourceDocument retired(String externalId, RetireReason reason) {
        return new SourceDocument(UUID.randomUUID(), externalId, DocumentStatus.RETIRED, reason, null);
    }

    private static SourceRef ref(String id, String parent) {
        return new SourceRef(id, id + ".pdf", "pdf", "t1", null, null, parent, null);
    }
}
