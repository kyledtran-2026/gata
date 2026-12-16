package net.peaxy.gata.intake.questions.preview;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.questions.preview.QuestionPreviewService.Preview;
import net.peaxy.gata.intake.questions.preview.QuestionPreviewService.SampleChunk;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Question previews: the questions the current model writes for a chunk, stored nowhere.
 *
 * <pre>
 * GET  /api/v1/chunks/{chunkId}/question-preview?profileId=&amp;perChunk=      a stored profile, or the project's
 * POST /api/v1/chunks/{chunkId}/question-preview?perChunk=                 YAML body: a draft profile
 * GET  /api/v1/projects/{projectId}/question-preview/sample?perKind=6      chunk ids to review, every kind
 * </pre>
 *
 * <p>A preview waits for the model: tens of seconds with a reasoning model. Clients should allow
 * minutes before timing out.
 *
 * <p>Previews store nothing, so they need READ, the POST with a draft profile included. A
 * {@code profileId} is checked against the chunk's customer by the service ({@code requireVisible}).
 */
@RestController
@RequestMapping("/api/v1")
public class QuestionPreviewController {

    private static final String YAML = "application/yaml";

    private final QuestionPreviewService previews;

    public QuestionPreviewController(QuestionPreviewService previews) {
        this.previews = previews;
    }

    @Access(type = ResourceType.CHUNK, param = "chunkId", level = Level.READ)
    @GetMapping("/chunks/{chunkId}/question-preview")
    public Preview preview(@PathVariable UUID chunkId, @RequestParam(required = false) @Nullable UUID profileId,
                           @RequestParam(required = false) @Nullable Integer perChunk) {
        return previews.preview(chunkId, profileId, perChunk);
    }

    @Access(type = ResourceType.CHUNK, param = "chunkId", level = Level.READ)
    @PostMapping(value = "/chunks/{chunkId}/question-preview",
            consumes = {YAML, "text/yaml", MediaType.TEXT_PLAIN_VALUE, MediaType.APPLICATION_JSON_VALUE})
    public Preview previewDraft(@PathVariable UUID chunkId, @RequestBody String yaml,
                                @RequestParam(required = false) @Nullable Integer perChunk) {
        return previews.previewDraft(chunkId, yaml, perChunk);
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/question-preview/sample")
    public List<SampleChunk> sample(@PathVariable UUID projectId, @RequestParam(defaultValue = "6") int perKind) {
        return previews.sample(projectId, perKind);
    }

    /** The chat server is down or overloaded: worth retrying later, unlike a 400 or 404. */
    @ExceptionHandler(LlmException.Unavailable.class)
    ProblemDetail unavailable(LlmException.Unavailable e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "Chat model unavailable: " + e.getMessage());
    }
}
