package net.peaxy.gata.intake.ingestion;

import net.peaxy.gata.intake.ingestion.RunRefreshRepository.ProjectDocument;
import net.peaxy.gata.intake.ingestion.RunRefreshRepository.RunState;
import net.peaxy.gata.intake.ingestion.RunRefreshService.ProjectRefresh;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The single-run errors stay as they were; a project refresh turns the same refusals into skipped documents. */
class RunRefreshServiceTest {

    private static final List<Integer> STEPS = List.of(10, 20, 25, 30, 40, 60, 70, 100);
    private static final UUID PROJECT = UUID.randomUUID();

    private RunRefreshRepository refreshes;
    private IngestionService ingestion;
    private IngestionRepository projects;
    private RunRefreshService service;

    @BeforeEach
    void setUp() {
        refreshes = mock(RunRefreshRepository.class);
        ingestion = mock(IngestionService.class);
        projects = mock(IngestionRepository.class);
        service = new RunRefreshService(refreshes, ingestion, projects);
        when(projects.findActiveProject(PROJECT))
                .thenReturn(Optional.of(new ProjectRef(PROJECT, UUID.randomUUID(), "customer", "project")));
    }

    private UUID run(String status, boolean requestAccepted) {
        UUID runId = UUID.randomUUID();
        when(refreshes.state(runId)).thenReturn(Optional.of(new RunState(STEPS, STEPS, status)));
        when(refreshes.request(runId, 60, Refresh.Mode.STALE)).thenReturn(requestAccepted);
        return runId;
    }

    private static ProjectDocument document(String name, UUID runId) {
        return new ProjectDocument(UUID.randomUUID(), name, runId);
    }

    @Test
    void singleRunKeepsItsHttpErrors() {
        UUID busy = run("RUNNING", false);
        assertThatThrownBy(() -> service.refresh(busy, 60, Refresh.Mode.STALE))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        UUID unknown = UUID.randomUUID();
        when(refreshes.state(unknown)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.refresh(unknown, 60, Refresh.Mode.STALE))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));

        UUID done = run("DONE", true);
        assertThatThrownBy(() -> service.refresh(done, 26, Refresh.Mode.STALE))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void projectRefreshRequestsEachRunAndSkipsTheRest() {
        UUID done = run("DONE", true);
        UUID failed = run("FAILED", true);
        UUID busy = run("RUNNING", false);
        when(refreshes.projectDocuments(PROJECT)).thenReturn(List.of(
                document("a.pdf", done), document("b.pdf", busy), document("c.pdf", null), document("d.pdf", failed)));

        ProjectRefresh result = service.refreshProject(PROJECT, 60, Refresh.Mode.STALE);

        assertThat(result.documents()).isEqualTo(4);
        assertThat(result.requested()).extracting(RunRefreshService.RequestedRun::runId).containsExactly(done, failed);
        assertThat(result.skipped()).extracting(RunRefreshService.SkippedDocument::document)
                .containsExactly("b.pdf", "c.pdf");
        assertThat(result.skipped().getFirst().reason()).contains("RUNNING");
        assertThat(result.skipped().get(1).runId()).isNull();
    }

    @Test
    void stepMissingFromTheListIsSkippedNotFatal() {
        UUID runId = UUID.randomUUID();
        List<Integer> noQuestions = List.of(10, 20, 25, 30, 40, 70, 100);
        when(refreshes.state(runId)).thenReturn(Optional.of(new RunState(noQuestions, noQuestions, "DONE")));
        when(refreshes.projectDocuments(PROJECT)).thenReturn(List.of(document("csv-export.csv", runId)));

        ProjectRefresh result = service.refreshProject(PROJECT, 60, Refresh.Mode.STALE);

        assertThat(result.requested()).isEmpty();
        assertThat(result.skipped().getFirst().reason()).contains("not in the document type's step list");
        verify(refreshes, never()).request(any(), anyInt(), any());
    }

    @Test
    void projectRequestErrorsComeBeforeAnyRun() {
        assertThatThrownBy(() -> service.refreshProject(PROJECT, 60, Refresh.Mode.NONE))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.refreshProject(PROJECT, 20, Refresh.Mode.STALE))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));

        UUID unknown = UUID.randomUUID();
        when(projects.findActiveProject(unknown)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.refreshProject(unknown, 60, Refresh.Mode.STALE))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(refreshes, never()).projectDocuments(any());
    }
}
