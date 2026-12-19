package net.peaxy.gata.intake.ingestion.step;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RefreshTest {

    private static final Instant REQUESTED = Instant.parse("2026-12-07T12:00:00Z");
    private static final Instant BEFORE = REQUESTED.minusSeconds(3600);
    private static final Instant AFTER = REQUESTED.plusSeconds(60);

    @Test
    void noneKeepsEverything() {
        assertFalse(Refresh.NONE.requested());
        assertFalse(Refresh.NONE.redo("old", "old", BEFORE, "new", "new"));
        assertFalse(Refresh.NONE.redo(null, null, null, "new", "new"));
    }

    @Test
    void staleRedoesAnotherModelOrPromptOnly() {
        Refresh stale = new Refresh(Refresh.Mode.STALE, REQUESTED);

        assertTrue(stale.redo("old", "p1", BEFORE, "new", "p1"));
        assertTrue(stale.redo("new", "p0", BEFORE, "new", "p1"));
        assertTrue(stale.redo("new", null, BEFORE, "new", "p1"), "no recorded prompt version is outdated");
        assertFalse(stale.redo("new", "p1", BEFORE, "new", "p1"));
    }

    @Test
    void allRedoesWhatWasWrittenBeforeTheRequest() {
        Refresh all = new Refresh(Refresh.Mode.ALL, REQUESTED);

        assertTrue(all.redo("new", "p1", BEFORE, "new", "p1"));
        assertTrue(all.redo("new", "p1", null, "new", "p1"));
        assertFalse(all.redo("new", "p1", AFTER, "new", "p1"), "a retried attempt keeps what it redid");
    }

    @Test
    void failedKeepsEveryDescription() {
        Refresh failed = new Refresh(Refresh.Mode.FAILED, REQUESTED);

        assertTrue(failed.requested());
        assertFalse(failed.redo("old", "p0", BEFORE, "new", "p1"));
    }

    @Test
    void requestTimeGoesWithAMode() {
        assertThrows(IllegalArgumentException.class, () -> new Refresh(Refresh.Mode.STALE, null));
        assertThrows(IllegalArgumentException.class, () -> new Refresh(null, REQUESTED));
    }
}
