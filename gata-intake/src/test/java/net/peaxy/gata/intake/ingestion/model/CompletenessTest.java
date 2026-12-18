package net.peaxy.gata.intake.ingestion.model;

import net.peaxy.gata.intake.ingestion.model.RunStepResult.Status;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CompletenessTest {

    private static final Instant DONE_AT = Instant.parse("2026-12-18T10:00:00Z");

    private static RunStepResult result(int step, Status status) {
        boolean ok = status == Status.DONE;
        return new RunStepResult(step, "step" + step, status, null, null, null, null,
                ok ? null : BigDecimal.ONE, ok ? null : "why", DONE_AT);
    }

    @Test
    void aRunNotCompletedHasNoCompletenessYet() {
        assertThat(Completeness.of(null, List.of(result(600, Status.PARTIAL)))).isNull();
    }

    @Test
    void onlyDoneResultsAreComplete() {
        assertThat(Completeness.of(DONE_AT, List.of(result(200, Status.DONE), result(600, Status.DONE))))
                .isEqualTo(Completeness.COMPLETE);
        assertThat(Completeness.of(DONE_AT, List.of())).isEqualTo(Completeness.COMPLETE);
    }

    @Test
    void aPartialOrSkippedStepLeavesAGap() {
        assertThat(Completeness.of(DONE_AT, List.of(result(200, Status.DONE), result(600, Status.PARTIAL))))
                .isEqualTo(Completeness.COMPLETE_WITH_GAPS);
        assertThat(Completeness.of(DONE_AT, List.of(result(320, Status.SKIPPED))))
                .isEqualTo(Completeness.COMPLETE_WITH_GAPS);
    }
}
