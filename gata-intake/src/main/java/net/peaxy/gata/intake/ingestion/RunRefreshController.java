package net.peaxy.gata.intake.ingestion;

import net.peaxy.gata.intake.ingestion.RunRefreshService.ProjectRefresh;
import net.peaxy.gata.intake.ingestion.model.RunStatus;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Refreshes: re-running finished runs from a step.
 *
 * <pre>
 * POST /api/v1/runs/{runId}/refresh?fromStep=describe_images&amp;mode=STALE
 * POST /api/v1/projects/{projectId}/refresh?fromStep=questions&amp;mode=STALE
 * POST /api/v1/projects/{projectId}/refresh?fromStep=600&amp;mode=FAILED&amp;onlyGaps=true
 * </pre>
 *
 * <p>{@code fromStep} is a step's code or its id ({@link Step#parse}): {@code questions} and
 * {@code 600} are the same request. An unknown step is 400, naming the known ones.
 *
 * <p>A run refresh re-runs a DONE or FAILED run from {@code fromStep} with its document type's
 * current step list, so steps added to the pipeline since the run was created run too. STALE
 * redoes results written by another model or prompt version, ALL redoes every result, FAILED only
 * failed and missing ones. 202 with the run status; 400 for a step after which nothing can be
 * refreshed or that is not in the document type's step list; 404 for an unknown run; 409 while the
 * run is being worked on.
 *
 * <p>A project refresh requests the same for the active run of every document of the project. 202
 * with the runs requested and the documents skipped, each with its reason; 404 for an unknown
 * project; 400 for a mode or step no run could take. A run being worked on is skipped, not an
 * error, so the call can be repeated once it finishes and picks up only what was skipped.
 * {@code onlyGaps=true} takes only the runs whose result for {@code fromStep} is PARTIAL or
 * SKIPPED; with mode FAILED that redoes just the items still failed.
 */
@RestController
@RequestMapping("/api/v1")
public class RunRefreshController {

    private final RunRefreshService service;

    public RunRefreshController(RunRefreshService service) {
        this.service = service;
    }

    @Access(type = ResourceType.RUN, param = "runId", level = Level.WRITE)
    @PostMapping("/runs/{runId}/refresh")
    public ResponseEntity<RunStatus> refresh(@PathVariable UUID runId,
                                             @RequestParam(defaultValue = "describe_images") Step fromStep,
                                             @RequestParam(defaultValue = "STALE") Refresh.Mode mode) {
        return ResponseEntity.accepted().body(service.refresh(runId, fromStep, mode));
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @PostMapping("/projects/{projectId}/refresh")
    public ResponseEntity<ProjectRefresh> refreshProject(@PathVariable UUID projectId,
                                                         @RequestParam Step fromStep,
                                                         @RequestParam(defaultValue = "STALE") Refresh.Mode mode,
                                                         @RequestParam(defaultValue = "false") boolean onlyGaps) {
        return ResponseEntity.accepted().body(service.refreshProject(projectId, fromStep, mode, onlyGaps));
    }
}
