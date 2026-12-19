package net.peaxy.gata.intake.ingestion;

import net.peaxy.gata.intake.ingestion.RunRefreshRepository.ProjectDocument;
import net.peaxy.gata.intake.ingestion.RunRefreshRepository.RunState;
import net.peaxy.gata.intake.ingestion.RunRefreshService.ProjectRefresh;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.model.RunStepResult;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.Step;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The single-run errors stay as they were; a project refresh turns the same refusals into skipped documents. */
class RunRefreshServiceTest {

    private static final List<Step> STEPS = List.of(Step.UPLOAD, Step.PARSE_MINERU, Step.DESCRIBE_IMAGES,
            Step.CHUNK, Step.QUESTIONS, Step.EMBED, Step.COMPLETED);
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
        when(refreshes.request(runId, Step.QUESTIONS, Refresh.Mode.STALE)).thenReturn(requestAccepted);
        return runId;
    }

    private UUID run(String status, Refresh.Mode mode) {
        UUID runId = UUID.randomUUID();
        when(refreshes.state(runId)).thenReturn(Optional.of(new RunState(STEPS, STEPS, status)));
        when(refreshes.request(runId, Step.QUESTIONS, mode)).thenReturn(true);
        return runId;
    }

    private static ProjectDocument document(String name, UUID runId) {
        return document(name, runId, null);
    }

    private static ProjectDocument document(String name, UUID runId, RunStepResult.Status result) {
        return new ProjectDocument(UUID.randomUUID(), name, runId, result);
    }

    @Test
    void singleRunKeepsItsHttpErrors() {
        UUID busy = run("RUNNING", false);
        assertThatThrownBy(() -> service.refresh(busy, Step.QUESTIONS, Refresh.Mode.STALE))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        UUID unknown = UUID.randomUUID();
        when(refreshes.state(unknown)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.refresh(unknown, Step.QUESTIONS, Refresh.Mode.STALE))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));

        UUID done = run("DONE", true);
        assertThatThrownBy(() -> service.refresh(done, Step.REREAD_TABLE_PAGES, Refresh.Mode.STALE))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void projectRefreshRequestsEachRunAndSkipsTheRest() {
        UUID done = run("DONE", true);
        UUID failed = run("FAILED", true);
        UUID busy = run("RUNNING", false);
        when(refreshes.projectDocuments(PROJECT, Step.QUESTIONS)).thenReturn(List.of(
                document("a.pdf", done), document("b.pdf", busy), document("c.pdf", null), document("d.pdf", failed)));

        ProjectRefresh result = service.refreshProject(PROJECT, Step.QUESTIONS, Refresh.Mode.STALE, false);

        assertThat(result.documents()).isEqualTo(4);
        assertThat(result.requested()).extracting(RunRefreshService.RequestedRun::runId).containsExactly(done, failed);
        assertThat(result.skipped()).extracting(RunRefreshService.SkippedDocument::document)
                .containsExactly("b.pdf", "c.pdf");
        assertThat(result.skipped().getFirst().reason()).contains("RUNNING");
        assertThat(result.skipped().get(1).runId()).isNull();
    }

    @Test
    void onlyGapsTakesTheRunsWhoseStepIsPartialOrSkipped() {
        UUID partial = run("DONE", Refresh.Mode.FAILED);
        UUID skipped = run("DONE", Refresh.Mode.FAILED);
        UUID done = run("DONE", Refresh.Mode.FAILED);
        UUID noResult = run("DONE", Refresh.Mode.FAILED);
        when(refreshes.projectDocuments(PROJECT, Step.QUESTIONS)).thenReturn(List.of(
                document("a.pdf", partial, RunStepResult.Status.PARTIAL),
                document("b.pdf", done, RunStepResult.Status.DONE),
                document("c.pdf", skipped, RunStepResult.Status.SKIPPED),
                document("d.pdf", noResult, null)));

        ProjectRefresh result = service.refreshProject(PROJECT, Step.QUESTIONS, Refresh.Mode.FAILED, true);

        assertThat(result.onlyGaps()).isTrue();
        assertThat(result.requested()).extracting(RunRefreshService.RequestedRun::runId)
                .containsExactly(partial, skipped);
        // Messages name a step as Step.toString() writes it: its id and its code.
        assertThat(result.skipped()).extracting(RunRefreshService.SkippedDocument::reason).containsExactly(
                "step 600 (questions) is DONE; no gap to fill",
                "no result for step 600 (questions); a refresh without onlyGaps runs it");
        verify(refreshes, never()).request(done, Step.QUESTIONS, Refresh.Mode.FAILED);
        verify(refreshes, never()).request(noResult, Step.QUESTIONS, Refresh.Mode.FAILED);
    }

    @Test
    void stepMissingFromTheListIsSkippedNotFatal() {
        UUID runId = UUID.randomUUID();
        List<Step> noQuestions = List.of(Step.UPLOAD, Step.PARSE_MINERU, Step.DESCRIBE_IMAGES, Step.CHUNK,
                Step.EMBED, Step.COMPLETED);
        when(refreshes.state(runId)).thenReturn(Optional.of(new RunState(noQuestions, noQuestions, "DONE")));
        when(refreshes.projectDocuments(PROJECT, Step.QUESTIONS)).thenReturn(List.of(document("csv-export.csv", runId)));

        ProjectRefresh result = service.refreshProject(PROJECT, Step.QUESTIONS, Refresh.Mode.STALE, false);

        assertThat(result.requested()).isEmpty();
        assertThat(result.skipped().getFirst().reason()).contains("not in the document type's step list");
        verify(refreshes, never()).request(any(), any(), any());
    }

    @Test
    void projectRequestErrorsComeBeforeAnyRun() {
        assertThatThrownBy(() -> service.refreshProject(PROJECT, Step.QUESTIONS, Refresh.Mode.NONE, false))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        // Both parsers come before the first step a refresh may start from.
        for (Step parsing : List.of(Step.PARSE_MINERU, Step.PARSE_AUTHORED)) {
            assertThatThrownBy(() -> service.refreshProject(PROJECT, parsing, Refresh.Mode.STALE, false))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        }

        UUID unknown = UUID.randomUUID();
        when(projects.findActiveProject(unknown)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.refreshProject(unknown, Step.QUESTIONS, Refresh.Mode.STALE, false))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(refreshes, never()).projectDocuments(any(), any());
    }
}
