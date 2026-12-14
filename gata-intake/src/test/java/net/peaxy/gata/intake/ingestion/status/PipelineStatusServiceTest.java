package net.peaxy.gata.intake.ingestion.status;

import net.peaxy.gata.intake.ingestion.status.PipelineStatus.RunFilter;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.State;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.StateCount;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.StepPhase;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.StepQueue;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.StepTime;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.Summary;
import net.peaxy.gata.intake.ingestion.worker.WorkerProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The summary pivot, step phases, and the request checks; the SQL itself is exercised against Postgres. */
class PipelineStatusServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");

    private PipelineStatusRepository repository;
    private PipelineStatusService service;

    @BeforeEach
    void setUp() {
        repository = mock(PipelineStatusRepository.class);
        WorkerProperties worker = new WorkerProperties(true, "local", Duration.ofSeconds(2), 10, Duration.ofMinutes(2),
                Duration.ofSeconds(30), 3, Duration.ofSeconds(30), Duration.ofSeconds(30),
                Map.of("default", 4, "20", 1, "25", 2));
        service = new PipelineStatusService(repository, worker, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void summaryCountsEveryStateAndQueuesOnlyUnfinishedRuns() {
        when(repository.stateCounts(any())).thenReturn(List.of(
                new StateCount(20, "data_parsing", State.RUNNING, 1),
                new StateCount(20, "data_parsing", State.QUEUED, 3),
                new StateCount(25, "image_description", State.RUNNING, 2),
                new StateCount(25, "image_description", State.RETRY_WAIT, 1),
                new StateCount(27, "table_extraction", State.FAILED, 1),
                new StateCount(100, "completed", State.COMPLETED, 12)));

        Summary summary = service.summary(null, true);

        assertThat(summary.at()).isEqualTo(NOW);
        assertThat(summary.total()).isEqualTo(20);
        assertThat(summary.states()).containsEntry(State.COMPLETED, 12).containsEntry(State.QUEUED, 3)
                .containsEntry(State.HELD, 0).hasSize(State.values().length);
        assertThat(summary.steps()).extracting(StepQueue::step).containsExactly(20, 25, 27);
        assertThat(summary.steps().getFirst()).isEqualTo(new StepQueue(20, "data_parsing", 1, 3, 0, 0, 0, 1));
        assertThat(summary.steps().get(1).limit()).isEqualTo(2);
        assertThat(summary.steps().get(2).limit()).as("default concurrency").isEqualTo(4);
    }

    @Test
    void summaryScopePassesProjectAndLatest() {
        UUID project = UUID.randomUUID();
        service.summary(project, true);
        verify(repository).stateCounts(RunFilter.scope(project, true));
    }

    @Test
    void stepPhaseFollowsTheCurrentPosition() {
        assertThat(StepTime.phase(2, 3, "RUNNING")).isEqualTo(StepPhase.DONE);
        assertThat(StepTime.phase(3, 3, "RUNNING")).isEqualTo(StepPhase.CURRENT);
        assertThat(StepTime.phase(3, 3, "PENDING")).isEqualTo(StepPhase.CURRENT);
        assertThat(StepTime.phase(3, 3, "DONE")).isEqualTo(StepPhase.DONE);
        assertThat(StepTime.phase(4, 3, "DONE")).isEqualTo(StepPhase.NOT_STARTED);
    }

    @Test
    void limitOutOfRangeIsRejectedBeforeQuerying() {
        for (int limit : new int[]{0, PipelineStatusService.MAX_LIMIT + 1}) {
            RunFilter filter = new RunFilter(List.of(), null, null, false, false, null, limit);
            assertThatThrownBy(() -> service.runs(filter))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verify(repository, never()).runs(any());
    }

    @Test
    void unknownRunIsNotFound() {
        UUID runId = UUID.randomUUID();
        when(repository.run(runId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.run(runId))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.attempts(runId))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(repository, never()).attempts(any());
    }
}
