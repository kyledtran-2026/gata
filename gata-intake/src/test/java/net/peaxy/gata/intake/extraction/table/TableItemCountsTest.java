package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.ingestion.step.ItemCounts;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** How the table steps turn their summaries into the step result's item counts. */
class TableItemCountsTest {

    @Test
    void everyTableIsAnItemAndDrawingsAreSkippedOnPurpose() {
        // 40 tables: 30 described, 8 skipped (drawings, layout, incomplete grids), 2 failed.
        Map<String, Object> summary = Map.of("tables", 40L, "described", 30L, "skipped", 8L, "failed", 2L,
                "drawing", 5L);

        ItemCounts c = TableExtractionStepHandler.counts(summary, "Cut off at 4096 tokens");

        assertThat(c).isEqualTo(new ItemCounts(40, 30, 2, 8, "Cut off at 4096 tokens"));
        assertThat(c.coverage()).isEqualTo(30.0 / 32);
    }

    @Test
    void aTableLeftPendingCountsAgainstCoverage() {
        ItemCounts c = TableExtractionStepHandler.counts(Map.of("tables", 3L, "described", 2L), null);

        assertThat(c.coverage()).isEqualTo(2.0 / 3);
        assertThat(c.firstError()).isNull();
    }
}
