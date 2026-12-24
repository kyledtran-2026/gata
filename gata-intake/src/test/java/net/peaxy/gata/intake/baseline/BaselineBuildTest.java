package net.peaxy.gata.intake.baseline;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static net.peaxy.gata.intake.baseline.BaselineFixtures.COMPLETED;
import static net.peaxy.gata.intake.baseline.BaselineFixtures.PROFILE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** When a stored build no longer stands for its run. */
class BaselineBuildTest {

    private static final BaselineRecipe SIMPLE = BaselineRecipe.simple(new SimpleChunker.Settings(400, 60));
    private static final BaselineRecipe STRUCTURE = BaselineRecipe.structure(PROFILE);
    private static final Instant BUILT = COMPLETED.plusSeconds(60);

    private static BaselineBuild build(BaselineRecipe recipe) {
        return new BaselineBuild(new UUID(2, 1), BaselineLevel.SIMPLE, (short) 1, recipe, 2, 2, 0, 20, BUILT);
    }

    @Test
    void aBuildMadeAsItWouldBeNowIsCurrent() {
        assertNull(build(SIMPLE).staleReason((short) 1, SIMPLE, COMPLETED));
        assertNull(build(STRUCTURE).staleReason((short) 1, STRUCTURE, COMPLETED));
        assertNull(build(STRUCTURE).staleReason((short) 1, null, COMPLETED),
                "a run without a recorded profile is not rebuilt forever");
    }

    @Test
    void anotherVersionSettingsProfileOrSpaceMakesItStale() {
        BaselineRecipe version = new BaselineRecipe("0", SIMPLE.settings());
        assertTrue(build(version).staleReason((short) 1, SIMPLE, COMPLETED).contains("version 0"));

        BaselineRecipe smaller = BaselineRecipe.simple(new SimpleChunker.Settings(300, 60));
        assertNotNull(build(smaller).staleReason((short) 1, SIMPLE, COMPLETED));

        BaselineRecipe nextProfile = BaselineRecipe.structure(new BaselineRun.Profile(new UUID(0, 10), "generic", 4));
        assertNotNull(build(STRUCTURE).staleReason((short) 1, nextProfile, COMPLETED));

        assertEquals("Built in embedding space 1; the ACTIVE one is 2",
                build(SIMPLE).staleReason((short) 2, SIMPLE, COMPLETED));
        assertNotNull(build(SIMPLE).staleReason(null, null, COMPLETED));
    }

    @Test
    void aRefreshOfTheRunMakesItStale() {
        assertNotNull(build(SIMPLE).staleReason((short) 1, SIMPLE, BUILT.plusSeconds(1)), "finished after the build");
        assertNotNull(build(SIMPLE).staleReason((short) 1, SIMPLE, null), "still running");
    }
}
