package net.peaxy.gata.intake.llm.failure;

import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.llm.failure.LlmFailureRepository.Detail;
import net.peaxy.gata.intake.llm.failure.LlmFailureRepository.Summary;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.UUID;

/**
 * Failed model calls, for reading and for sending again (claude/step-outcomes.md, section 5).
 *
 * <pre>
 * GET /api/v1/runs/{runId}/llm-failures?step=questions&amp;kind=TRUNCATED
 * GET /api/v1/runs/{runId}/llm-failures/{failureId}
 * GET /api/v1/runs/{runId}/llm-failures/{failureId}/request?model=qwen3-14b&amp;inlineImages=true
 * GET /api/v1/projects/{projectId}/llm-failures?step=&amp;kind=&amp;model=&amp;limit=50&amp;before=
 * </pre>
 *
 * <p>{@code step} is a step's code or its id: {@code step=questions} and {@code step=600} are the
 * same filter.
 *
 * <p>Read access to the run or project is enough: a request holds the document's text, which is
 * exactly as visible as the document's chunks. 404 for an unknown run or project (from the access
 * check) or a failure not in the run; 409 when an image the request needs is no longer stored; 400
 * for a bad step, kind or limit.
 */
@RestController
@RequestMapping("/api/v1")
public class LlmFailureController {

    private final LlmFailureService service;

    public LlmFailureController(LlmFailureService service) {
        this.service = service;
    }

    /** The run's failures without request and response, oldest first, so an item's calls are in order. */
    @Access(type = ResourceType.RUN, param = "runId", level = Level.READ)
    @GetMapping("/runs/{runId}/llm-failures")
    public List<Summary> forRun(@PathVariable UUID runId,
                                @RequestParam(required = false) Step step,
                                @RequestParam(required = false) FailedCall.Kind kind) {
        return service.forRun(runId, step, kind);
    }

    /** One failure in full: request (images as placeholders), images, and response. */
    @Access(type = ResourceType.RUN, param = "runId", level = Level.READ)
    @GetMapping("/runs/{runId}/llm-failures/{failureId}")
    public Detail detail(@PathVariable UUID runId, @PathVariable UUID failureId) {
        return service.detail(runId, failureId);
    }

    /** Only the request body, ready to POST to any OpenAI-compatible /v1/chat/completions. */
    @Access(type = ResourceType.RUN, param = "runId", level = Level.READ)
    @GetMapping(value = "/runs/{runId}/llm-failures/{failureId}/request", produces = MediaType.APPLICATION_JSON_VALUE)
    public ObjectNode request(@PathVariable UUID runId, @PathVariable UUID failureId,
                              @RequestParam(required = false) String model,
                              @RequestParam(defaultValue = "true") boolean inlineImages) {
        return service.request(runId, failureId, model, inlineImages);
    }

    /** Failures of every run of the project's documents, newest first; follow {@code next} for older ones. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/llm-failures")
    public LlmFailureService.Page forProject(@PathVariable UUID projectId,
                                             @RequestParam(required = false) Step step,
                                             @RequestParam(required = false) FailedCall.Kind kind,
                                             @RequestParam(required = false) String model,
                                             @RequestParam(required = false) UUID before,
                                             @RequestParam(defaultValue = "50") int limit) {
        return service.forProject(projectId, step, kind, model, before, limit);
    }
}
