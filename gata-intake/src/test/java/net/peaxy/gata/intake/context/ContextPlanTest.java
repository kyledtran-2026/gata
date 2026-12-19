package net.peaxy.gata.intake.context;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.chunking.ChunkText;
import net.peaxy.gata.intake.chunking.GenerationStatus;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What step 500 does with each chunk. */
class ContextPlanTest {

    private static final String MODEL = "gemma";
    private static final String VERSION = "v1";
    private static final Instant WRITTEN = Instant.parse("2026-12-10T00:00:00Z");

    private static ContextProperties props(boolean enabled) {
        return new ContextProperties(enabled, List.of(ChunkKind.TEXT), 40, 2048, 30);
    }

    private static ContextPlan.Chunk chunk(int ordinal, int section, ChunkKind kind, int tokens, ContextPlan.Stored stored) {
        String header = stored == null ? "SG818 Manual\nCHAPTER 6 > 6-4.3 PME Installation"
                : stored.baseHeader() + (stored.context() == null ? "" : "\n" + stored.context());
        return new ContextPlan.Chunk(new UUID(0, ordinal), ordinal, section, kind, header,
                "Step " + ordinal + " text of a procedure that runs on for a while.", tokens, stored);
    }

    private static ContextPlan.Stored done(String model, String version, Instant created) {
        return new ContextPlan.Stored("SG818 Manual\nCHAPTER 6 > 6-4.3 PME Installation", GenerationStatus.DONE,
                "Steps of installing the PME.", model, version, created);
    }

    @Test
    void offRemovesEveryLine() {
        ContextPlan.Plan plan = ContextPlan.of(List.of(chunk(1, 3, ChunkKind.TEXT, 100, done(MODEL, VERSION, WRITTEN)),
                chunk(2, 3, ChunkKind.TEXT, 100, null)), props(false), Refresh.NONE, MODEL, VERSION);

        assertEquals(1, plan.restore().size());
        assertTrue(plan.todo().isEmpty());
        assertEquals(0, plan.selected());
    }

    @Test
    void otherKindsAndShortChunksGetNone() {
        ContextPlan.Plan plan = ContextPlan.of(List.of(chunk(1, 3, ChunkKind.TABLE_ROWS, 100, null),
                chunk(2, 3, ChunkKind.TEXT, 10, done(MODEL, VERSION, WRITTEN)),
                chunk(3, 3, ChunkKind.TEXT, 100, null)), props(true), Refresh.NONE, MODEL, VERSION);

        assertEquals(List.of(2), plan.restore().stream().map(ContextPlan.Chunk::ordinal).toList());
        assertEquals(List.of(3), plan.todo().stream().map(t -> t.chunk().ordinal()).toList());
        assertEquals(1, plan.selected());
    }

    @Test
    void aDoneLineIsKeptUnlessTheRefreshSaysSo() {
        List<ContextPlan.Chunk> chunks = List.of(chunk(1, 3, ChunkKind.TEXT, 100, done(MODEL, "old", WRITTEN)));

        assertEquals(1, ContextPlan.of(chunks, props(true), Refresh.NONE, MODEL, VERSION).keep().size());
        ContextPlan.Plan stale = ContextPlan.of(chunks, props(true),
                new Refresh(Refresh.Mode.STALE, Instant.parse("2026-12-13T00:00:00Z")), MODEL, VERSION);
        assertEquals(1, stale.todo().size());
        assertEquals(1, stale.redone());
    }

    @Test
    void aFailedLineIsTriedAgainOnTheBaseHeader() {
        ContextPlan.Stored failed = new ContextPlan.Stored("BASE HEADER", GenerationStatus.FAILED, null, MODEL, VERSION, WRITTEN);
        ContextPlan.Todo t = ContextPlan.of(List.of(chunk(1, 3, ChunkKind.TEXT, 100, failed)), props(true), Refresh.NONE,
                MODEL, VERSION).todo().getFirst();

        assertEquals("BASE HEADER", t.baseHeader());
        assertEquals(ChunkText.embedSha256("BASE HEADER", t.chunk().text()), t.baseSha256());
    }

    @Test
    void aChunkAfterTheFirstOfItsSectionIsShownTheOpening() {
        ContextPlan.Plan plan = ContextPlan.of(List.of(chunk(5, 3, ChunkKind.TEXT, 100, null),
                chunk(6, 3, ChunkKind.TEXT, 100, null), chunk(7, 4, ChunkKind.TEXT, 100, null)), props(true),
                Refresh.NONE, MODEL, VERSION);

        assertNull(plan.todo().get(0).opening());
        assertTrue(plan.todo().get(1).opening().startsWith("Step 5 text of a procedure"), plan.todo().get(1).opening());
        assertTrue(plan.todo().get(1).opening().endsWith("..."), "cut at 30 characters");
        assertNull(plan.todo().get(2).opening());
    }

    @Test
    void theLineIsTheLastRowOfTheHeader() {
        assertEquals("Doc\nPath\nSteps 8 to 14 of removing the hinge.",
                ContextPlan.header("Doc\nPath", "Steps 8 to 14 of removing the hinge."));
        assertEquals("Doc\nPath", ContextPlan.header("Doc\nPath", null));
    }
}
