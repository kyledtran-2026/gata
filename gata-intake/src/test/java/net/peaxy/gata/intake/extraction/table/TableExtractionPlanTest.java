package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.table.NormalizedTable.Row;
import net.peaxy.gata.intake.extraction.table.TableRepository.DescriptionPlan;
import net.peaxy.gata.intake.extraction.table.TableRepository.Saved;
import net.peaxy.gata.intake.extraction.table.TableRepository.SkipReason;
import net.peaxy.gata.intake.extraction.table.TableRepository.Status;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.mineru.content.BBox;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TableExtractionPlanTest {

    private static final NormalizedTable GRID = new NormalizedTable(List.of("A", "B"), List.of(List.of("A", "B")),
            List.of(new Row(1, List.of("1", "2"), 3)), 3, 3, 0, List.of());
    private static final NormalizedTable NO_ROWS = new NormalizedTable(List.of("A", "B"), List.of(List.of("A", "B")),
            List.of(), 3, 3, 0, List.of());

    /** Every page of the table has rows, from MinerU or from step 310. */
    private static final boolean COMPLETE = true;
    /** A page of the table is still without rows. */
    private static final boolean INCOMPLETE = false;

    private static TableCandidate candidate(TableCategory category) {
        TableCandidate.Part part = new TableCandidate.Part(7, 3, "1-4", new BBox(100, 100, 900, 500), null,
                TableCandidate.PartStatus.EXTRACTED, null);
        return new TableCandidate(category, TableCandidate.Source.TABLE_BLOCK, 7, "Table 1-1 Parts", null,
                List.of("1-4"), 1, 2, List.of(part), TableCandidate.Signals.NONE, List.of(), null);
    }

    @Test
    void dataTablesWithRowsOnEveryPageAreDescribed() {
        assertEquals(new DescriptionPlan.Pending(), plan(TableCategory.REAL_COMPLETE, GRID, COMPLETE, null));
        assertEquals(new DescriptionPlan.Skip(SkipReason.NO_ROWS), plan(TableCategory.REAL_COMPLETE, NO_ROWS, COMPLETE, null));
        assertEquals(new DescriptionPlan.Skip(SkipReason.INCOMPLETE),
                plan(TableCategory.REAL_INCOMPLETE, GRID, INCOMPLETE, null));
        assertEquals(new DescriptionPlan.Pending(), plan(TableCategory.REAL_INCOMPLETE, GRID, COMPLETE, null),
                "an incomplete table whose missing pages step 310 read is described");
        assertEquals(new DescriptionPlan.Skip(SkipReason.INCOMPLETE),
                plan(TableCategory.IMAGE_TABLE, NO_ROWS, INCOMPLETE, null), "an image table step 310 has not read");
        assertEquals(new DescriptionPlan.Pending(), plan(TableCategory.IMAGE_TABLE, GRID, COMPLETE, null),
                "an image table step 310 read is described");
        for (TableCategory c : List.of(TableCategory.DRAWING, TableCategory.LAYOUT)) {
            assertEquals(new DescriptionPlan.Skip(SkipReason.NOT_A_DATA_TABLE), plan(c, GRID, COMPLETE, null));
        }
    }

    private static final String MODEL = "gemma-4-31B-it-Q3_K_M";

    private static DescriptionPlan plan(TableCategory category, NormalizedTable grid, boolean complete, Saved saved) {
        return TableExtractionStepHandler.plan(candidate(category), grid, complete, saved, "a", Refresh.NONE, MODEL);
    }

    private static Saved described(String sha, String model, String prompt, Instant at) {
        return new Saved(UUID.randomUUID(), sha, Status.DESCRIBED, model, prompt, at);
    }

    @Test
    void descriptionIsKeptOnlyForUnchangedContentThatWasDescribed() {
        Instant at = Instant.parse("2026-12-01T00:00:00Z");
        String prompt = TableDescriber.PROMPT_VERSION;

        assertEquals(new DescriptionPlan.Keep(),
                plan(TableCategory.REAL_COMPLETE, GRID, COMPLETE, described("a", MODEL, prompt, at)));
        assertEquals(new DescriptionPlan.Pending(),
                plan(TableCategory.REAL_COMPLETE, GRID, COMPLETE, described("b", MODEL, prompt, at)));
        assertEquals(new DescriptionPlan.Pending(), plan(TableCategory.REAL_COMPLETE, GRID, COMPLETE,
                new Saved(UUID.randomUUID(), "a", Status.FAILED, null, null, null)));
        assertEquals(new DescriptionPlan.Keep(),
                plan(TableCategory.REAL_COMPLETE, GRID, COMPLETE, described("a", "old-model", "old", at)),
                "without a refresh, a description from another model is kept");
    }

    @Test
    void refreshRedoesOutdatedDescriptions() {
        Instant before = Instant.parse("2026-12-01T00:00:00Z");
        Instant requested = Instant.parse("2026-12-07T00:00:00Z");
        Instant after = Instant.parse("2026-12-07T01:00:00Z");
        String prompt = TableDescriber.PROMPT_VERSION;
        TableCandidate real = candidate(TableCategory.REAL_COMPLETE);
        Refresh stale = new Refresh(Refresh.Mode.STALE, requested);
        Refresh all = new Refresh(Refresh.Mode.ALL, requested);

        assertEquals(new DescriptionPlan.Pending(), TableExtractionStepHandler.plan(real, GRID, COMPLETE,
                described("a", "old-model", prompt, before), "a", stale, MODEL));
        assertEquals(new DescriptionPlan.Pending(), TableExtractionStepHandler.plan(real, GRID, COMPLETE,
                described("a", MODEL, "0123456789ab", before), "a", stale, MODEL));
        assertEquals(new DescriptionPlan.Keep(), TableExtractionStepHandler.plan(real, GRID, COMPLETE,
                described("a", MODEL, prompt, before), "a", stale, MODEL));
        assertEquals(new DescriptionPlan.Pending(), TableExtractionStepHandler.plan(real, GRID, COMPLETE,
                described("a", MODEL, prompt, before), "a", all, MODEL));
        assertEquals(new DescriptionPlan.Keep(), TableExtractionStepHandler.plan(real, GRID, COMPLETE,
                        described("a", MODEL, prompt, after), "a", all, MODEL),
                "a retried ALL refresh keeps what it already redid");
    }
}