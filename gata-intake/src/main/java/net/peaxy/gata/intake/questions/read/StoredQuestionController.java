package net.peaxy.gata.intake.questions.read;

import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Stored questions for test sets (claude/question-export-plan.md).
 *
 * <pre>
 * GET /api/v1/projects/{projectId}/questions/sample?n=&amp;seed=&amp;kinds=TEXT,FIGURE&amp;maxQuestionNo=&amp;distinctChunks=&amp;documentIds=&amp;format=
 * GET /api/v1/documents/{documentId}/questions/summary?runId=
 * GET /api/v1/documents/{documentId}/questions?runId=&amp;after=&amp;limit=&amp;format=
 * </pre>
 *
 * In the regular API rather than the dev API: they read a tenant's own data, as question-preview
 * does, and building an evaluation set must work with a customer key where the dev API is off.
 * READ on the project or document in the path; the service checks documents and runs named in
 * parameters against it.
 *
 * <p>{@code format=evaluation} answers the sample or the page as an evaluation set in YAML
 * ({@link EvaluationExport}); {@code format} absent or {@code json} answers JSON. Each form has its
 * own handler, chosen by the parameter, so each declares one return type; any other value reaches
 * the JSON handler and is refused there with the values there are.
 */
@RestController
@RequestMapping("/api/v1")
public class StoredQuestionController {

    /** The response header carrying a YAML page's next cursor, which JSON carries as {@code next}. */
    public static final String NEXT_CURSOR_HEADER = "Gata-Next-Cursor";

    private static final MediaType YAML = MediaType.parseMediaType("application/yaml;charset=UTF-8");
    private static final String EVALUATION = "format=evaluation";

    private final StoredQuestionService service;

    public StoredQuestionController(StoredQuestionService service) {
        this.service = service;
    }

    /** Lists arrive comma-separated ({@code kinds=TEXT,FIGURE}) or repeated; kinds are parsed by the service for its message. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/questions/sample")
    public QuestionSample sample(@PathVariable UUID projectId,
                                 @RequestParam(required = false) @Nullable Integer n,
                                 @RequestParam(required = false) @Nullable Long seed,
                                 @RequestParam(required = false) @Nullable List<String> kinds,
                                 @RequestParam(required = false) @Nullable Integer maxQuestionNo,
                                 @RequestParam(required = false) @Nullable Boolean distinctChunks,
                                 @RequestParam(required = false) @Nullable List<UUID> documentIds,
                                 @RequestParam(required = false) @Nullable String format) {
        requireJson(format);
        return service.sample(projectId,
                new StoredQuestionService.SampleRequest(n, seed, kinds, maxQuestionNo, distinctChunks, documentIds));
    }

    /** The sample as an evaluation set; n is at most 1,000 already, the most a set may hold. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping(value = "/projects/{projectId}/questions/sample", params = EVALUATION)
    public ResponseEntity<String> sampleAsEvaluation(@PathVariable UUID projectId,
                                                     @RequestParam(required = false) @Nullable Integer n,
                                                     @RequestParam(required = false) @Nullable Long seed,
                                                     @RequestParam(required = false) @Nullable List<String> kinds,
                                                     @RequestParam(required = false) @Nullable Integer maxQuestionNo,
                                                     @RequestParam(required = false) @Nullable Boolean distinctChunks,
                                                     @RequestParam(required = false) @Nullable List<UUID> documentIds) {
        QuestionSample sample = service.sample(projectId,
                new StoredQuestionService.SampleRequest(n, seed, kinds, maxQuestionNo, distinctChunks, documentIds));
        return ResponseEntity.ok().contentType(YAML).body(EvaluationExport.sample(sample));
    }

    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.READ)
    @GetMapping("/documents/{documentId}/questions/summary")
    public QuestionSummary summary(@PathVariable UUID documentId,
                                   @RequestParam(required = false) @Nullable UUID runId) {
        return service.summary(documentId, runId);
    }

    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.READ)
    @GetMapping("/documents/{documentId}/questions")
    public QuestionPage page(@PathVariable UUID documentId,
                             @RequestParam(required = false) @Nullable UUID runId,
                             @RequestParam(required = false) @Nullable String after,
                             @RequestParam(required = false) @Nullable Integer limit,
                             @RequestParam(required = false) @Nullable String format) {
        requireJson(format);
        return service.page(documentId, runId, after, limit);
    }

    /**
     * One page as an evaluation set. {@code limit} is at most 1,000 here, the most a set may hold,
     * so every page can be posted to /search/evaluate on its own. The next cursor is in the
     * {@value #NEXT_CURSOR_HEADER} header and in the set's comment; on the last page neither.
     */
    @Access(type = ResourceType.DOCUMENT, param = "documentId", level = Level.READ)
    @GetMapping(value = "/documents/{documentId}/questions", params = EVALUATION)
    public ResponseEntity<String> pageAsEvaluation(@PathVariable UUID documentId,
                                                   @RequestParam(required = false) @Nullable UUID runId,
                                                   @RequestParam(required = false) @Nullable String after,
                                                   @RequestParam(required = false) @Nullable Integer limit) {
        if (limit != null && limit > EvaluationExport.MAX_QUESTIONS) {
            throw new QuestionReadException.Invalid("limit must be at most " + EvaluationExport.MAX_QUESTIONS
                    + " with format=evaluation, the most questions /search/evaluate takes in one set");
        }
        QuestionPage page = service.page(documentId, runId, after, limit);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok().contentType(YAML);
        if (page.next() != null) {
            response.header(NEXT_CURSOR_HEADER, page.next());
        }
        return response.body(EvaluationExport.page(page));
    }

    /** Reached for every format but evaluation, which has its own handlers. */
    private static void requireJson(@Nullable String format) {
        if (format != null && !format.isBlank() && !format.strip().equalsIgnoreCase("json")) {
            throw new QuestionReadException.Invalid("format must be json or evaluation, not " + format.strip());
        }
    }
}
