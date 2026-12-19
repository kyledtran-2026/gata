package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.ingestion.step.ModelService;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StepDecisionPauseTest {

    private static final StepResult DOWN = StepResult.paused(ModelService.CHAT, "Chat model unavailable: refused");

    @Test
    void aPauseGivesTheRunBackWithoutAResultRow() {
        StepDecision d = StepDecision.of(DOWN, false, 1, 3, 0, 10, () -> "");
        assertEquals(AttemptOutcome.PAUSED, d.attempt());
        assertEquals(StepDecision.RunAction.PAUSE, d.run());
        assertNull(d.row());
        assertEquals(AttemptStatus.FAILED, d.attempt().status());
    }

    @Test
    void aPauseAtTheLastAttemptStillPauses() {
        StepDecision d = StepDecision.of(DOWN, false, 3, 3, 0, 10, () -> "");
        assertEquals(StepDecision.RunAction.PAUSE, d.run());
    }

    @Test
    void anOptionalStepPausesRatherThanSkipping() {
        StepDecision d = StepDecision.of(DOWN, true, 1, 3, 0, 10, () -> "");
        assertEquals(AttemptOutcome.PAUSED, d.attempt());
    }

    @Test
    void pausesBeyondTheLimitCountAsRetries() {
        StepDecision d = StepDecision.of(DOWN, false, 1, 3, 10, 10, () -> "");
        assertEquals(AttemptOutcome.RETRY, d.attempt());
        assertEquals(StepDecision.RunAction.RETRY, d.run());
        assertTrue(d.attemptError().contains("paused 10 times"), d.attemptError());
    }

    @Test
    void pausesBeyondTheLimitAtTheLastAttemptGiveUp() {
        StepDecision d = StepDecision.of(DOWN, false, 3, 3, 10, 10, () -> " over 1 h 02 min");
        assertEquals(AttemptOutcome.GAVE_UP, d.attempt());
        assertEquals(StepDecision.RunAction.FAILED, d.run());
    }

    @Test
    void probesBackOffUpToTheMaximum() {
        Duration interval = Duration.ofSeconds(30);
        Duration max = Duration.ofMinutes(5);
        assertEquals(Duration.ofSeconds(30), ServiceMonitor.backoff(interval, max, 0));
        assertEquals(Duration.ofSeconds(60), ServiceMonitor.backoff(interval, max, 1));
        assertEquals(Duration.ofSeconds(240), ServiceMonitor.backoff(interval, max, 3));
        assertEquals(max, ServiceMonitor.backoff(interval, max, 4));
        assertEquals(max, ServiceMonitor.backoff(interval, max, 1000));
    }
}
