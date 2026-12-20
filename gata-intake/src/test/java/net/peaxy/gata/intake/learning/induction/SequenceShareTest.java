package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.ChapterDash;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.Decimal;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SequenceShareTest {

    private static final UUID DOC = UUID.nameUUIDFromBytes("doc".getBytes());
    private static final UUID OTHER = UUID.nameUUIDFromBytes("other".getBytes());

    private static List<HeadingCandidate> candidates(UUID doc, String... texts) {
        return Arrays.stream(texts)
                .map(t -> new HeadingCandidate(doc, t, ExtractionProfile.Source.TITLE, 0, HeadingShape.of(t)))
                .toList();
    }

    @Test
    void siblingsCountUpAroundTheirChildren() {
        List<HeadingCandidate> c = candidates(DOC, "6-1. A", "6-1.1 B", "6-1.2 C", "6-2. D", "6-2.1 E", "6-3. F");

        SequenceShare.Result r = SequenceShare.of(new ChapterDash(4), c);

        assertEquals(3, r.pairs(), "6-1.2 after 6-1.1, 6-2 after 6-1, 6-3 after 6-2; children do not interrupt");
        assertEquals(3, r.continued());
        assertEquals(1.0, r.share(), 1e-9);
    }

    @Test
    void stepsOfABoundInManualRepeatAndJump() {
        List<HeadingCandidate> c = candidates(DOC, "6 Click OK", "1 Select the port", "6 Click OK", "2 Enter the name",
                "6 Click OK");

        SequenceShare.Result r = SequenceShare.of(new Decimal(1, 1), c);

        assertEquals(4, r.pairs());
        assertEquals(1, r.continued(), "only 1 after 6, a restart; 6 after 1, 2 after 6 and 6 after 2 jump");
        assertEquals(0.25, r.share(), 1e-9);
    }

    @Test
    void aNumberStartingAgainAtOneContinues() {
        List<HeadingCandidate> c = candidates(DOC, "(a) Start.", "(b) End.", "(a) Payment.", "(b) Late fees.", "(c) Deposit.");

        SequenceShare.Result r = SequenceShare.of(new NumberingTemplate.Parenthesized(true), c);

        assertEquals(4, r.pairs());
        assertEquals(4, r.continued(), "(a) after (b) starts the next article's clauses");
    }

    @Test
    void eachDocumentStartsAfresh() {
        List<HeadingCandidate> c = new ArrayList<>(candidates(DOC, "1 Scope", "2 Wiring"));
        c.addAll(candidates(OTHER, "1 Scope", "2 Wiring"));

        SequenceShare.Result r = SequenceShare.of(new Decimal(1, 2), c);

        assertEquals(2, r.pairs(), "the second document's 1 has no earlier sibling");
        assertEquals(2, r.continued());
    }

    @Test
    void noPairsIsNoEvidence() {
        assertEquals(0.0, SequenceShare.of(new Decimal(1, 2), candidates(DOC, "1 Scope")).share(), 1e-9);
        assertEquals(0, SequenceShare.of(new Decimal(1, 2), candidates(DOC, "General")).pairs());
    }
}
