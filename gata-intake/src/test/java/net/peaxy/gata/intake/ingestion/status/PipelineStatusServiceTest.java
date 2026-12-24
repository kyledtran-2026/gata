package net.peaxy.gata.intake.ingestion.status;

import net.peaxy.gata.intake.ingestion.status.PipelineStatus.RunFilter;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.State;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.StateCount;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.StepPhase;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.StepQueue;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.StepTime;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.Summary;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.worker.WorkerProperties;
import net.peaxy.gata.intake.security.ApiPrincipal;
import net.peaxy.gata.intake.security.CurrentCaller;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.AccessException;
import net.peaxy.gata.intake.security.access.AccessGuard;
import net.peaxy.gata.intake.security.access.Owner;
import net.peaxy.gata.intake.security.access.ResourceType;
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

/**
 * The summary pivot, step phases, the request checks, and how the lists are held to the caller's
 * key; the SQL itself is exercised against Postgres.
 */
class PipelineStatusServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");
    private static final UUID ACME = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID MANUALS = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID FOREIGN_DOCUMENT = UUID.fromString("00000000-0000-0000-0000-000000000b01");

    private PipelineStatusRepository repository;
    private PipelineStatusService service;
    private ApiPrincipal caller = new ApiPrincipal.Platform("config[0]");

    @BeforeEach
    void setUp() {
        repository = mock(PipelineStatusRepository.class);
        WorkerProperties worker = new WorkerProperties(true, "local", Duration.ofSeconds(2), 10, Duration.ofMinutes(2),
                Duration.ofSeconds(30), 3, Duration.ofSeconds(30), Duration.ofSeconds(30),
                Map.of("default", 4, "parse-mineru", 1, "300", 2));
        CurrentCaller current = new CurrentCaller() {
            @Override
            public ApiPrincipal get() {
                return caller;
            }
        };
        AccessGuard access = new AccessGuard(current, (type, id) -> switch (type) {
            case PROJECT -> id.equals(MANUALS)
                    ? Optional.<Owner>of(new Owner.OfProject(ACME, MANUALS)) : Optional.<Owner>empty();
            case DOCUMENT -> id.equals(FOREIGN_DOCUMENT)
                    ? Optional.<Owner>of(new Owner.OfProject(OTHER, UUID.randomUUID())) : Optional.<Owner>empty();
            default -> Optional.<Owner>empty();
        });
        service = new PipelineStatusService(repository, worker, access, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void summaryCountsEveryStateAndQueuesOnlyUnfinishedRuns() {
        when(repository.stateCounts(any())).thenReturn(List.of(
                new StateCount(Step.PARSE_MINERU, State.RUNNING, 1),
                new StateCount(Step.PARSE_MINERU, State.QUEUED, 3),
                new StateCount(Step.PARSE_MINERU, State.DISABLED, 2),
                new StateCount(Step.DESCRIBE_IMAGES, State.RUNNING, 2),
                new StateCount(Step.DESCRIBE_IMAGES, State.RETRY_WAIT, 1),
                new StateCount(Step.EXTRACT_TABLES, State.FAILED, 1),
                new StateCount(Step.COMPLETED, State.COMPLETED, 12),
                new StateCount(Step.COMPLETED, State.COMPLETED_WITH_GAPS, 4)));

        Summary summary = service.summary(null, true);

        assertThat(summary.at()).isEqualTo(NOW);
        assertThat(summary.total()).isEqualTo(26);
        assertThat(summary.states()).containsEntry(State.COMPLETED, 12).containsEntry(State.COMPLETED_WITH_GAPS, 4)
                .containsEntry(State.QUEUED, 3)
                .containsEntry(State.HELD, 0).hasSize(State.values().length);
        assertThat(summary.steps()).as("completed runs, with gaps or not, wait at no step")
                .extracting(StepQueue::step).containsExactly(Step.PARSE_MINERU, Step.DESCRIBE_IMAGES, Step.EXTRACT_TABLES);
        assertThat(summary.steps().getFirst()).isEqualTo(new StepQueue(Step.PARSE_MINERU, 1, 3, 0, 0, 2, 0, 1));
        assertThat(summary.steps().get(1).limit()).isEqualTo(2);
        assertThat(summary.steps().get(2).limit()).as("default concurrency").isEqualTo(4);
    }

    @Test
    void summaryScopePassesProjectAndLatest() {
        service.summary(MANUALS, true);
        verify(repository).stateCounts(RunFilter.scope(MANUALS, true));
    }

    @Test
    void aCustomerKeySeesOnlyItsCustomersRuns() {
        caller = new ApiPrincipal.Customer(UUID.randomUUID(), ACME, Level.READ, NOW.plus(Duration.ofDays(1)));

        service.summary(null, false);
        service.active(null);
        service.runs(new RunFilter(List.of(), null, null, false, false, null, 100));

        verify(repository).stateCounts(RunFilter.scope(ACME, null, false));
        verify(repository).active(ACME, null);
        verify(repository).runs(new RunFilter(List.of(), ACME, null, null, false, false, null, 100));
    }

    @Test
    void aProjectKeySeesOnlyItsProjectsRunsWhateverItAsksFor() {
        caller = new ApiPrincipal.Project(UUID.randomUUID(), ACME, MANUALS, Level.READ, NOW.plus(Duration.ofDays(1)));

        service.active(null);

        verify(repository).active(ACME, MANUALS);
    }

    @Test
    void filtersOutsideTheCallersReachAreNotFound() {
        caller = new ApiPrincipal.Customer(UUID.randomUUID(), ACME, Level.READ, NOW.plus(Duration.ofDays(1)));
        UUID otherProject = UUID.randomUUID();

        assertThatThrownBy(() -> service.summary(otherProject, false)).isInstanceOf(AccessException.NotFound.class);
        assertThatThrownBy(() -> service.runs(new RunFilter(List.of(), null, FOREIGN_DOCUMENT, false, false, null, 10)))
                .isInstanceOf(AccessException.NotFound.class)
                .hasMessageContaining(ResourceType.DOCUMENT.label());
        verify(repository, never()).runs(any());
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
