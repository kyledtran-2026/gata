package net.peaxy.gata.intake.ingestion;

import com.fasterxml.jackson.annotation.JsonProperty;
import net.peaxy.gata.intake.ingestion.RunRefreshRepository.ProjectDocument;
import net.peaxy.gata.intake.ingestion.model.RunStatus;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.Step;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Re-runs a run from a step, with a refresh mode that tells the model steps which stored results
 * to redo (see {@link Refresh}). For catching a run up with a new model, prompt, or pipeline step,
 * or retrying the descriptions that failed; a new run (upload with incrementRun) is the way to
 * start over from parsing.
 *
 * <p>Every step from {@code fromStep} on runs again, not only the model steps, because later steps
 * are built from earlier results: chunks (400) include image and table descriptions, and embeddings
 * (700) are made from chunks. While the refresh runs the run is not completed, but the document
 * keeps it as its active run, so its existing data stays searchable until it is replaced.
 *
 * <p><b>Step list.</b> A run copies its document type's step list when it is created, so changing
 * the pipeline does not disturb runs in progress. A refresh copies it again: catching a run up
 * with the pipeline includes its steps, and without this a step added later (table re-extraction,
 * 310) would be skipped by every older run, and {@code fromStep} could not even name it. Steps the
 * pipeline gained or dropped are logged.
 *
 * <p><b>Projects.</b> {@link #refreshProject} requests the same refresh for the active run of every
 * document of a project, so a collection catches up with one call: questions added to a project
 * that was ingested without them, or a new question profile. Each run is requested on its own; a
 * run that cannot be refreshed (being worked on, or its type's step list lacks the step) is
 * reported as skipped and the others go ahead. The worker then takes them like any pending run, so
 * a large project is processed over hours, as its model steps take.
 *
 * <p><b>Filling gaps.</b> With {@code onlyGaps}, a project refresh takes only the active runs whose
 * result for {@code fromStep} is PARTIAL or SKIPPED; the rest are skipped with the result they
 * have. Mode FAILED then redoes only the items still failed, so a run with three failed chunks
 * makes three model calls, and the later steps rebuild what those change.
 */
@Service
public class RunRefreshService {

    private static final Logger LOG = LoggerFactory.getLogger(RunRefreshService.class);

    /**
     * The first step after the file has become a content list. Refreshing from parsing (MinerU or the
     * authored-file converter) or earlier would change element indexes under the stored results, so
     * fromStep must be at least this. The language check only reads the list, so a document that
     * failed it goes on from there, without parsing again, once its project's language is corrected:
     * the refresh gives the run the project's current language.
     */
    static final Step FIRST_AFTER_PARSING = Step.CHECK_LANGUAGE;

    /** A run of a project refresh that was put back to {@code fromStep}. */
    public record RequestedRun(UUID runId, UUID documentId, String document) {
    }

    /**
     * A document of a project refresh that was not refreshed.
     *
     * @param runId  its active run; null when it has none
     * @param reason why, in words
     */
    public record SkippedDocument(UUID documentId, String document, @Nullable UUID runId, String reason) {
    }

    /** What a project refresh requested; the runs themselves are processed by the worker afterwards. */
    public record ProjectRefresh(UUID projectId, Step fromStep, Refresh.Mode mode, boolean onlyGaps, int documents,
                                 List<RequestedRun> requested, List<SkippedDocument> skipped) {

        /** The step's code beside its id, which JSON writes as {@code fromStep}. */
        @JsonProperty
        public String fromStepCode() {
            return fromStep.code();
        }
    }

    /** The outcome of asking for one run's refresh, before it becomes a response or an error. */
    sealed interface Attempt permits Requested, Refused {
    }

    record Requested(RunRefreshRepository.RunState state) implements Attempt {
    }

    /** @param status what the single-run endpoint answers with */
    record Refused(HttpStatus status, String reason) implements Attempt {
    }

    private final RunRefreshRepository refreshes;
    private final IngestionService ingestion;
    /** For the active-project check, so the soft-delete rule for projects and customers lives in one query. */
    private final IngestionRepository projects;

    public RunRefreshService(RunRefreshRepository refreshes, IngestionService ingestion, IngestionRepository projects) {
        this.refreshes = refreshes;
        this.ingestion = ingestion;
        this.projects = projects;
    }

    public RunStatus refresh(UUID runId, Step fromStep, Refresh.Mode mode) {
        checkRequest(fromStep);
        return switch (attempt(runId, fromStep, mode)) {
            case Requested r -> ingestion.runStatus(runId);
            case Refused r -> throw new ResponseStatusException(r.status(), r.reason());
        };
    }

    /**
     * Requests the refresh for the active run of every document of the project, in file name order.
     * Documents without a completed run, runs that cannot be refreshed now, and with
     * {@code onlyGaps} runs without a gap at {@code fromStep}, are skipped with their reason. 404
     * for an unknown or deleted project; 400 for a step no run could take.
     */
    public ProjectRefresh refreshProject(UUID projectId, Step fromStep, Refresh.Mode mode, boolean onlyGaps) {
        checkRequest(fromStep);
        if (projects.findActiveProject(projectId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
        }
        List<ProjectDocument> documents = refreshes.projectDocuments(projectId, fromStep);
        List<RequestedRun> requested = new ArrayList<>();
        List<SkippedDocument> skipped = new ArrayList<>();
        for (ProjectDocument d : documents) {
            if (d.activeRunId() == null) {
                skipped.add(new SkippedDocument(d.documentId(), d.filename(), null,
                        "no completed run; it gets every step when its run completes"));
                continue;
            }
            if (onlyGaps && (d.result() == null || !d.result().isGap())) {
                skipped.add(new SkippedDocument(d.documentId(), d.filename(), d.activeRunId(), noGap(fromStep, d)));
                continue;
            }
            switch (attempt(d.activeRunId(), fromStep, mode)) {
                case Requested r -> requested.add(new RequestedRun(d.activeRunId(), d.documentId(), d.filename()));
                case Refused r -> skipped.add(new SkippedDocument(d.documentId(), d.filename(), d.activeRunId(), r.reason()));
            }
        }
        LOG.info("Project {}: refresh {} from step {}{} requested for {} of {} documents, {} skipped", projectId,
                mode, fromStep, onlyGaps ? " (only gaps)" : "", requested.size(), documents.size(), skipped.size());
        return new ProjectRefresh(projectId, fromStep, mode, onlyGaps, documents.size(), List.copyOf(requested),
                List.copyOf(skipped));
    }

    /** Why a run without a gap at the step is left alone, saying what it has instead. */
    static String noGap(Step fromStep, ProjectDocument d) {
        return d.result() == null
                ? "no result for step " + fromStep + "; a refresh without onlyGaps runs it"
                : "step " + fromStep + " is " + d.result() + "; no gap to fill";
    }

    /**
     * Checks that apply to the request as a whole, before any run is looked at. The mode needs none:
     * every {@link Refresh.Mode} is one a run can take, and anything else is refused (400) when the
     * request parameter is bound.
     */
    private static void checkRequest(Step fromStep) {
        if (fromStep.isBefore(FIRST_AFTER_PARSING)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "fromStep must come after parsing (step "
                    + FIRST_AFTER_PARSING + " or later); upload with incrementRun=true to start a new run from the"
                    + " beginning");
        }
    }

    /** Puts one run back to {@code fromStep} if it can be refreshed; never throws for the run's own state. */
    Attempt attempt(UUID runId, Step fromStep, Refresh.Mode mode) {
        RunRefreshRepository.RunState state = refreshes.state(runId).orElse(null);
        if (state == null) {
            return new Refused(HttpStatus.NOT_FOUND, "Run " + runId + " not found");
        }
        if (!state.currentSteps().contains(fromStep)) {
            return new Refused(HttpStatus.BAD_REQUEST,
                    "Step " + fromStep + " is not in the document type's step list " + state.currentSteps());
        }
        if (!refreshes.request(runId, fromStep, mode)) {
            return new Refused(HttpStatus.CONFLICT, "Run " + runId + " is " + state.stepStatus()
                    + "; only DONE or FAILED runs can be refreshed");
        }
        if (!state.added().isEmpty() || !state.removed().isEmpty()) {
            LOG.info("Run {}: step list {} -> {} (added {}, removed {})", runId, state.runSteps(),
                    state.currentSteps(), state.added(), state.removed());
        }
        LOG.info("Run {}: refresh {} from step {}", runId, mode, fromStep);
        return new Requested(state);
    }
}
