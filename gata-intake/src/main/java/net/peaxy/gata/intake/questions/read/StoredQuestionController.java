package net.peaxy.gata.intake.questions.read;

import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.jspecify.annotations.Nullable;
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
 * GET /api/v1/projects/{projectId}/questions/sample?n=&amp;seed=&amp;kinds=TEXT,FIGURE&amp;maxQuestionNo=&amp;distinctChunks=&amp;documentIds=
 * GET /api/v1/documents/{documentId}/questions/summary?runId=
 * GET /api/v1/documents/{documentId}/questions?runId=&amp;after=&amp;limit=
 * </pre>
 *
 * In the regular API rather than the dev API: they read a tenant's own data, as question-preview
 * does, and building an evaluation set must work with a customer key where the dev API is off.
 * READ on the project or document in the path; the service checks documents and runs named in
 * parameters against it.
 */
@RestController
@RequestMapping("/api/v1")
public class StoredQuestionController {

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
                                 @RequestParam(required = false) @Nullable List<UUID> documentIds) {
        return service.sample(projectId,
                new StoredQuestionService.SampleRequest(n, seed, kinds, maxQuestionNo, distinctChunks, documentIds));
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
                             @RequestParam(required = false) @Nullable Integer limit) {
        return service.page(documentId, runId, after, limit);
    }
}
