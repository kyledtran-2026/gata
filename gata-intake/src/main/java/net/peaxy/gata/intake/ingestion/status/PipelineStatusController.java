package net.peaxy.gata.intake.ingestion.status;

import net.peaxy.gata.intake.ingestion.status.PipelineStatus.ActiveAttempt;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.Attempt;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.Run;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.RunDetail;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.RunFilter;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.State;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.Summary;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import net.peaxy.gata.intake.security.access.Unscoped;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Read-only status of the ingestion pipeline, for monitoring without SQL and for the future UI.
 *
 * <pre>
 * GET /api/v1/pipeline/summary?projectId=&amp;latest=false
 * GET /api/v1/pipeline/active?projectId=
 * GET /api/v1/pipeline/runs?state=RUNNING&amp;state=FAILED&amp;projectId=&amp;documentId=&amp;open=false&amp;latest=false&amp;before=&amp;limit=100
 * GET /api/v1/pipeline/runs/{runId}
 * GET /api/v1/pipeline/runs/{runId}/attempts
 * </pre>
 *
 * <p>{@code summary} counts runs by state and, per step, the unfinished ones against the step's
 * worker limit. {@code active} lists the attempts running now with item progress and lease, the
 * place to look for a slow or stuck step. {@code runs} is gata_run_status, newest first; page with
 * {@code before} set to the {@code created} of the last row. {@code runs/{runId}} is one run with
 * every step of its step list; {@code attempts} is its step log with errors and details.
 *
 * <p>Every call is a single read of the views, cheap enough to poll every few seconds. 400 for a
 * bad state or limit, 404 for an unknown run.
 */
@RestController
@RequestMapping("/api/v1/pipeline")
public class PipelineStatusController {

    private static final String SCOPED_LIST = "PipelineStatusService narrows the rows with AccessGuard.scope";

    private final PipelineStatusService service;

    public PipelineStatusController(PipelineStatusService service) {
        this.service = service;
    }

    @Unscoped(level = Level.READ, reason = SCOPED_LIST)
    @GetMapping("/summary")
    public Summary summary(@RequestParam(required = false) @Nullable UUID projectId,
                           @RequestParam(defaultValue = "false") boolean latest) {
        return service.summary(projectId, latest);
    }

    @Unscoped(level = Level.READ, reason = SCOPED_LIST)
    @GetMapping("/active")
    public List<ActiveAttempt> active(@RequestParam(required = false) @Nullable UUID projectId) {
        return service.active(projectId);
    }

    @Unscoped(level = Level.READ, reason = SCOPED_LIST + "; a documentId is resolved to its project first")
    @GetMapping("/runs")
    public List<Run> runs(@RequestParam(name = "state", required = false) @Nullable List<State> states,
                          @RequestParam(required = false) @Nullable UUID projectId,
                          @RequestParam(required = false) @Nullable UUID documentId,
                          @RequestParam(defaultValue = "false") boolean open,
                          @RequestParam(defaultValue = "false") boolean latest,
                          @RequestParam(required = false) @Nullable Instant before,
                          @RequestParam(defaultValue = "100") int limit) {
        return service.runs(new RunFilter(states == null ? List.of() : states, projectId, documentId, open, latest,
                before, limit));
    }

    @Access(type = ResourceType.RUN, param = "runId", level = Level.READ)
    @GetMapping("/runs/{runId}")
    public RunDetail run(@PathVariable UUID runId) {
        return service.run(runId);
    }

    @Access(type = ResourceType.RUN, param = "runId", level = Level.READ)
    @GetMapping("/runs/{runId}/attempts")
    public List<Attempt> attempts(@PathVariable UUID runId) {
        return service.attempts(runId);
    }
}
