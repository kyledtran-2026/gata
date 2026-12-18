package net.peaxy.gata.intake.release;

import net.peaxy.gata.core.release.Channel;
import net.peaxy.gata.core.release.ExclusionReason;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReleaseDecisionTest {

    static ReleaseCandidate ready(String title, boolean required) {
        return new ReleaseCandidate(UUID.randomUUID(), title, required, UUID.randomUUID(), 1, UUID.randomUUID(),
                10, 60, 50, 50);
    }

    static ReleaseCandidate notRun(String title, boolean required) {
        return new ReleaseCandidate(UUID.randomUUID(), title, required, UUID.randomUUID(), 1, null, 0, null, 0, null);
    }

    @Test
    void verdictsFollowTheRunsEmbeddingRecord() {
        assertTrue(ready("a", true).exclusion().isEmpty());
        assertEquals(ExclusionReason.NO_ACTIVE_RUN, notRun("a", true).exclusion().orElseThrow());
        ReleaseCandidate noRow = new ReleaseCandidate(UUID.randomUUID(), "a", true, UUID.randomUUID(), 1,
                UUID.randomUUID(), 10, null, 0, null);
        assertEquals(ExclusionReason.NOT_EMBEDDED, noRow.exclusion().orElseThrow());
        ReleaseCandidate partContent = new ReleaseCandidate(UUID.randomUUID(), "a", true, UUID.randomUUID(), 1,
                UUID.randomUUID(), 10, 59, 50, 50);
        assertEquals(ExclusionReason.NOT_EMBEDDED, partContent.exclusion().orElseThrow());
        ReleaseCandidate partQuestions = new ReleaseCandidate(UUID.randomUUID(), "a", true, UUID.randomUUID(), 1,
                UUID.randomUUID(), 10, 58, 50, 48);
        assertEquals(ExclusionReason.QUESTIONS_MISSING, partQuestions.exclusion().orElseThrow());
        ReleaseCandidate noQuestions = new ReleaseCandidate(UUID.randomUUID(), "a", true, UUID.randomUUID(), 1,
                UUID.randomUUID(), 10, 10, 0, 0);
        assertTrue(noQuestions.exclusion().isEmpty(), "step 600 off: no questions is complete");
    }

    @Test
    void everythingReadyIsComplete() {
        ReleaseDecision d = ReleaseDecision.of(List.of(ready("a", true), ready("b", false)), Channel.PRODUCTION);
        assertTrue(d.complete());
        assertEquals(2, d.included().size());
    }

    @Test
    void anOptionalDocumentLeftOutMakesTheReleaseIncomplete() {
        ReleaseDecision d = ReleaseDecision.of(List.of(ready("a", true), notRun("draft", false)), Channel.QA);
        assertFalse(d.complete());
        assertEquals(ExclusionReason.NO_ACTIVE_RUN, d.excluded().getFirst().reason());
    }

    @Test
    void aRequiredDocumentLeftOutBlocksEveryChannel() {
        for (Channel c : Channel.values()) {
            ReleaseApiException.Blocked e = assertThrows(ReleaseApiException.Blocked.class,
                    () -> ReleaseDecision.of(List.of(ready("a", true), notRun("TM-1234", true)), c));
            assertTrue(e.getMessage().contains("TM-1234"), e.getMessage());
        }
    }

    @Test
    void productionMustBeComplete() {
        assertThrows(ReleaseApiException.Blocked.class,
                () -> ReleaseDecision.of(List.of(ready("a", true), notRun("draft", false)), Channel.PRODUCTION));
    }

    @Test
    void anEmptyReleaseIsRefused() {
        assertThrows(ReleaseApiException.Blocked.class, () -> ReleaseDecision.of(List.of(), Channel.QA));
        assertThrows(ReleaseApiException.Blocked.class,
                () -> ReleaseDecision.of(List.of(notRun("draft", false)), Channel.QA));
    }
}
