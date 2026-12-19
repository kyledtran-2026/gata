package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.ingestion.model.RunStepResult.Status;
import net.peaxy.gata.intake.ingestion.step.ItemCounts;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.ingestion.worker.StepDecision.RunAction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The decision table of the step-outcomes design, one test per cell. */
class StepDecisionTest {

    private static final int MAX = 3;
    private static final Supplier<String> OVER = () -> " over 12 min";

    private static StepDecision decide(StepResult result, boolean optional, int attempt) {
        return StepDecision.of(result, optional, attempt, MAX, OVER);
    }

    // ---------------------------------------------------------------- Done

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void doneWithoutFailedItemsIsDone(boolean optional) {
        StepDecision d = decide(StepResult.done(Map.of(), ItemCounts.of(10, 8, 0, 2)), optional, 1);

        assertThat(d.attempt()).isEqualTo(AttemptOutcome.DONE);
        assertThat(d.run()).isEqualTo(RunAction.DONE);
        assertThat(d.runError()).isNull();
        assertThat(d.row()).isEqualTo(new StepDecision.Row(Status.DONE, ItemCounts.of(10, 8, 0, 2), null));
    }

    @Test
    void doneWithoutItemsLeavesTheCountsEmpty() {
        StepDecision d = decide(StepResult.done(Map.of("pages", 12)), false, 1);

        assertThat(d.row()).isEqualTo(new StepDecision.Row(Status.DONE, null, null));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void doneWithFailedItemsIsPartialAndTheRunMovesOn(boolean optional) {
        ItemCounts items = new ItemCounts(120, 100, 3, 17, "chunk 42: cut off");

        StepDecision d = decide(StepResult.done(Map.of(), items), optional, 2);

        assertThat(d.attempt()).isEqualTo(AttemptOutcome.DONE);
        assertThat(d.attemptError()).isNull();
        assertThat(d.run()).isEqualTo(RunAction.DONE);
        assertThat(d.row()).isEqualTo(new StepDecision.Row(Status.PARTIAL, items, "chunk 42: cut off"));
    }

    @Test
    void aPartialStepWithoutAnExampleSaysHowManyFailed() {
        StepDecision d = decide(StepResult.done(Map.of(), ItemCounts.of(10, 8, 2, 0)), true, 1);

        assertThat(d.row().error()).isEqualTo("2 of 10 items failed");
    }

    // ---------------------------------------------------------------- Retry

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retryWithAttemptsLeftRetriesAndWritesNoResult(boolean optional) {
        StepDecision d = decide(StepResult.retry("model server down"), optional, MAX - 1);

        assertThat(d.attempt()).isEqualTo(AttemptOutcome.RETRY);
        assertThat(d.run()).isEqualTo(RunAction.RETRY);
        assertThat(d.runError()).isEqualTo("model server down");
        assertThat(d.row()).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retryAtTheLastAttemptFailsTheRunEvenForAnOptionalStep(boolean optional) {
        StepDecision d = decide(StepResult.retry("model server down"), optional, MAX);

        assertThat(d.attempt()).isEqualTo(AttemptOutcome.GAVE_UP);
        assertThat(d.attemptError()).isEqualTo("model server down");
        assertThat(d.run()).isEqualTo(RunAction.FAILED);
        assertThat(d.runError()).isEqualTo("Gave up after 3 attempts over 12 min: model server down");
        assertThat(d.row()).isEqualTo(new StepDecision.Row(Status.FAILED, null, d.runError()));
    }

    @Test
    void theTimeIsWorkedOutOnlyWhenTheRunGivesUp() {
        Supplier<String> over = () -> {
            throw new AssertionError("not needed for a retry with attempts left");
        };

        StepDecision.of(StepResult.retry("busy"), false, 1, MAX, over);
    }

    // ---------------------------------------------------------------- Fail

    @Test
    void failOnARequiredStepFailsTheRun() {
        StepDecision d = decide(StepResult.fail("content list unreadable"), false, 1);

        assertThat(d.attempt()).isEqualTo(AttemptOutcome.FAIL);
        assertThat(d.run()).isEqualTo(RunAction.FAILED);
        assertThat(d.runError()).isEqualTo("content list unreadable");
        assertThat(d.row()).isEqualTo(new StepDecision.Row(Status.FAILED, null, "content list unreadable"));
    }

    @Test
    void failOnAnOptionalStepSkipsItAndTheRunMovesOn() {
        StepDecision d = decide(StepResult.fail("no vision model configured"), true, 1);

        assertThat(d.attempt()).isEqualTo(AttemptOutcome.SKIPPED);
        assertThat(d.attempt().status()).as("a skipped attempt is DONE in the step log").isEqualTo(AttemptStatus.DONE);
        assertThat(d.attemptError()).isEqualTo("no vision model configured");
        assertThat(d.run()).isEqualTo(RunAction.DONE);
        assertThat(d.runError()).isNull();
        assertThat(d.row()).isEqualTo(new StepDecision.Row(Status.SKIPPED, null, "no vision model configured"));
    }

    // ---------------------------------------------------------------- rows

    @Test
    void rowsKeepTheChecksOfTheResultsTable() {
        assertThatThrownBy(() -> new StepDecision.Row(Status.DONE, null, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StepDecision.Row(Status.SKIPPED, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StepDecision.Row(Status.PARTIAL, ItemCounts.allOk(3), "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
