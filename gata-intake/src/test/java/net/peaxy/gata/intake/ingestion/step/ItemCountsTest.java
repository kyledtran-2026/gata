package net.peaxy.gata.intake.ingestion.step;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.offset;

/** The checks ItemCounts makes are the ones gata_run_step_results makes, so a bad count fails here first. */
class ItemCountsTest {

    @Test
    void coverageCountsOnlyItemsMeantToBeProcessed() {
        // 120 chunks, 17 too short on purpose, 100 with questions, 3 failed.
        ItemCounts c = new ItemCounts(120, 100, 3, 17, "chunk 42: cut off");

        assertThat(c.coverage()).isCloseTo(100.0 / 103, offset(1e-9));
        assertThat(c.partialError()).isEqualTo("chunk 42: cut off");
    }

    @Test
    void nothingMeantIsFullCoverage() {
        assertThat(ItemCounts.of(4, 0, 0, 4).coverage()).isEqualTo(1.0);
        assertThat(ItemCounts.of(0, 0, 0, 0).coverage()).isEqualTo(1.0);
    }

    @Test
    void partialErrorWithoutAnExampleSaysHowManyFailed() {
        assertThat(ItemCounts.of(10, 8, 2, 0).partialError()).isEqualTo("2 of 10 items failed");
    }

    @Test
    void anErrorWithoutFailuresIsDropped() {
        assertThat(new ItemCounts(5, 5, 0, 0, "stale").firstError()).isNull();
    }

    @Test
    void countsMustFitTheTotal() {
        assertThatThrownBy(() -> ItemCounts.of(10, 9, 2, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ItemCounts.of(10, -1, 0, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void countsComeFromSummaryRowsAsNumbers() {
        Map<String, Object> row = Map.of("described", 7L, "failed", 2);

        assertThat(ItemCounts.count(row, "described")).isEqualTo(7);
        assertThat(ItemCounts.count(row, "failed")).isEqualTo(2);
        assertThat(ItemCounts.count(row, "missing")).isZero();
    }
}
