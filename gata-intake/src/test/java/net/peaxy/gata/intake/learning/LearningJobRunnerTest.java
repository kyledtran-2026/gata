package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.ingestion.worker.WorkerProperties;
import net.peaxy.gata.intake.learning.LearningAnalyzer.LeaseLost;
import net.peaxy.gata.intake.learning.LearningAnalyzer.Placed;
import net.peaxy.gata.intake.learning.LearningAnalyzer.Result;
import net.peaxy.gata.intake.learning.LearningSessionRepository.Claim;
import net.peaxy.gata.intake.learning.LearningSessionRepository.NewProposal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The job stores an analysis in one go, and only while the session is still its own; a lost lease
 * drops the results quietly, and a failure sends the session back to COLLECTING with the error.
 */
class LearningJobRunnerTest {

    private static final UUID SESSION = UUID.randomUUID();
    private static final Claim CLAIM = new Claim(SESSION, UUID.randomUUID(), ProposalMethod.DETERMINISTIC, 4);
    private static final UUID MAIN = UUID.randomUUID();
    private static final UUID FOLDOUT = UUID.randomUUID();

    private LearningSessionRepository sessions;
    private LearningAnalyzer analyzer;
    private LearningJobRunner runner;

    @BeforeEach
    void setUp() {
        sessions = mock(LearningSessionRepository.class);
        analyzer = mock(LearningAnalyzer.class);
        WorkerProperties worker = new WorkerProperties(true, "host", Duration.ofSeconds(2), 10, Duration.ofMinutes(2),
                Duration.ofSeconds(30), 3, Duration.ofSeconds(30), Duration.ofSeconds(30), Map.of());
        runner = new LearningJobRunner(sessions, analyzer, LearningTestProperties.defaults(),
                mock(PlatformTransactionManager.class), JsonMapper.builder().build(), worker);
        when(sessions.claim(eq(runner.workerId()), any())).thenReturn(Optional.of(CLAIM));
    }

    private static Result result() {
        LearningReport report = new LearningReport(4, ProposalMethod.DETERMINISTIC, 2, List.of(), List.of(),
                List.of(), List.of(), List.of(), 10);
        NewProposal proposal = new NewProposal(1, ProposalGenerator.EXISTING, UUID.randomUUID(), 0.8, null, 0.8, null,
                null, null, Set.of(ProposalFlag.UNVALIDATED), "{}", LearningAnalyzer.EXISTING_VERSION, 10, null);
        return new Result(report, List.of(proposal), Map.of(MAIN, new Placed(1, SampleRole.TRAIN)),
                Map.of(FOLDOUT, SampleExclusion.NO_STRUCTURE));
    }

    @Test
    void theWorkerIdIsTheHostsWithASuffixOfItsOwn() {
        assertThat(runner.workerId()).matches("host-learning-[0-9a-f]{8}");
    }

    @Test
    void nothingWaitingMeansNothingDone() {
        when(sessions.claim(any(), any())).thenReturn(Optional.empty());

        assertThat(runner.pollOnce()).isFalse();
        verify(analyzer, never()).analyze(any(), any());
    }

    @Test
    void anAnalysisIsStoredWhileTheSessionIsStillItsOwn() {
        Result result = result();
        when(analyzer.analyze(eq(CLAIM), any())).thenReturn(result);
        when(sessions.lockOwned(SESSION, runner.workerId(), 4)).thenReturn(true);
        when(sessions.finish(eq(SESSION), eq(runner.workerId()), anyString())).thenReturn(true);

        assertThat(runner.pollOnce()).isTrue();

        InOrder order = inOrder(sessions);
        order.verify(sessions).lockOwned(SESSION, runner.workerId(), 4);
        order.verify(sessions).clearAnalysis(SESSION);
        order.verify(sessions).place(SESSION, MAIN, 1, SampleRole.TRAIN);
        order.verify(sessions).excludeByAnalysis(SESSION, FOLDOUT, SampleExclusion.NO_STRUCTURE);
        order.verify(sessions).supersede(SESSION, 4);
        order.verify(sessions).insertProposal(SESSION, 4, result.proposals().getFirst());
        order.verify(sessions).finish(eq(SESSION), eq(runner.workerId()), startsWith("{\"analysisNo\":4"));
        verify(sessions, never()).fail(any(), any(), any());
    }

    @Test
    void aSessionThatChangedMeanwhileKeepsItsNewState() {
        when(analyzer.analyze(eq(CLAIM), any())).thenReturn(result());
        when(sessions.lockOwned(SESSION, runner.workerId(), 4)).thenReturn(false);

        runner.pollOnce();

        verify(sessions, never()).clearAnalysis(any());
        verify(sessions, never()).insertProposal(any(), anyInt(), any());
        verify(sessions, never()).finish(any(), any(), any());
        verify(sessions, never()).fail(any(), any(), any());
    }

    @Test
    void aLostLeaseStopsQuietly() {
        when(analyzer.analyze(eq(CLAIM), any())).thenThrow(new LeaseLost(SESSION));

        runner.pollOnce();

        verify(sessions, never()).fail(any(), any(), any());
        verify(sessions, never()).finish(any(), any(), any());
    }

    @Test
    void aFailureSendsTheSessionBackWithTheError() {
        when(analyzer.analyze(eq(CLAIM), any())).thenThrow(new IllegalStateException("No sample could be analyzed"));

        runner.pollOnce();

        verify(sessions).fail(SESSION, runner.workerId(), "IllegalStateException: No sample could be analyzed");
    }

    @Test
    void aLongErrorIsCut() {
        when(analyzer.analyze(eq(CLAIM), any())).thenThrow(new IllegalStateException("x".repeat(5_000)));

        runner.pollOnce();

        verify(sessions).fail(eq(SESSION), eq(runner.workerId()),
                argThat(e -> e.length() == LearningJobRunner.MAX_ERROR_CHARS));
    }

    @Test
    void aHeartbeatWithinTheIntervalDoesNotTouchTheDatabase() {
        when(analyzer.analyze(eq(CLAIM), any())).thenAnswer(call -> {
            LearningAnalyzer.Heartbeat heartbeat = call.getArgument(1);
            heartbeat.beat(); // within the interval: no database call
            return result();
        });
        when(sessions.lockOwned(any(), any(), anyInt())).thenReturn(true);
        when(sessions.finish(any(), any(), any())).thenReturn(true);

        runner.pollOnce();

        verify(sessions, never()).heartbeat(any(), any(), any());
    }
}
