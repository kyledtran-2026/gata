package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.chunking.SplitWordDecisionRepository.DecisionRow;
import net.peaxy.gata.intake.chunking.SplitWordDecisionService.DecideResult;
import net.peaxy.gata.intake.chunking.SplitWordRepository.ProjectRow;
import net.peaxy.gata.intake.chunking.SplitWordRepository.RunRow;
import net.peaxy.gata.intake.extraction.structure.SplitWord;
import net.peaxy.gata.intake.extraction.structure.SplitWordDecision;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Hyphenated word forms: what step 400 did with them (per run, and per project over the documents'
 * active runs), and the project's decisions for the forms the vocabulary could not decide.
 *
 * <p>Decisions take effect the next time step 400 runs for a document, for example with
 * {@code POST /projects/{projectId}/refresh?fromStep=chunk&mode=STALE}.
 */
@RestController
@RequestMapping("/api/v1")
public class SplitWordController {

    static final int MAX_LIMIT = 2000;

    /** @param decision JOIN or KEEP */
    public record ReviewRequest(@Nullable String decision) {
    }

    private final SplitWordRepository repository;
    private final SplitWordDecisionService decisions;

    public SplitWordController(SplitWordRepository repository, SplitWordDecisionService decisions) {
        this.repository = repository;
        this.decisions = decisions;
    }

    /** {@code ?decision=JOIN|KEEP|UNDECIDED} to filter. */
    @Access(type = ResourceType.RUN, param = "runId", level = Level.READ)
    @GetMapping("/runs/{runId}/split-words")
    public List<RunRow> forRun(@PathVariable UUID runId, @RequestParam(required = false) @Nullable String decision) {
        if (!repository.runExists(runId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Run " + runId + " not found");
        }
        return repository.forRun(runId, decision(decision));
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/split-words")
    public List<ProjectRow> forProject(@PathVariable UUID projectId,
                                       @RequestParam(required = false) @Nullable String decision,
                                       @RequestParam(defaultValue = "500") int limit) {
        if (!repository.projectActive(projectId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
        }
        return repository.forProject(projectId, decision(decision), limit(limit));
    }

    /**
     * Asks the chat model about open forms (UNDECIDED in some active run, no decision yet), most
     * printed first, up to {@code limit} and {@code gata.split-words.max-forms}. Call again while
     * {@code remaining} is above 0. WRITE: the decisions are stored.
     */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @PostMapping("/projects/{projectId}/split-words/decide")
    public DecideResult decide(@PathVariable UUID projectId, @RequestParam(defaultValue = "500") int limit) {
        return decisions.decide(projectId, limit(limit));
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/split-word-decisions")
    public List<DecisionRow> decisions(@PathVariable UUID projectId) {
        return decisions.decisions(projectId);
    }

    /** A reviewer's JOIN or KEEP for a form ("hydrau-lic"); replaces a model's decision. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @PutMapping("/projects/{projectId}/split-word-decisions/{formKey}")
    public DecisionRow review(@PathVariable UUID projectId, @PathVariable String formKey,
                              @RequestBody ReviewRequest request) {
        return decisions.review(projectId, formKey, projectDecision(request.decision()));
    }

    /** Removes a decision, so the form goes back to the rules (and is asked again by the next decide). */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @DeleteMapping("/projects/{projectId}/split-word-decisions/{formKey}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID projectId, @PathVariable String formKey) {
        decisions.delete(projectId, formKey);
    }

    /** The chat server is down: decisions of earlier batches are stored, call again later. */
    @ExceptionHandler(LlmException.Unavailable.class)
    ProblemDetail unavailable(LlmException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    private static int limit(int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be between 1 and " + MAX_LIMIT);
        }
        return limit;
    }

    /** A filter on what step 400 did: the code of a {@link SplitWord.Decision}, or null for every form. */
    private static @Nullable String decision(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return SplitWord.Decision.valueOf(value.strip().toUpperCase(Locale.ROOT)).code();
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "decision must be JOIN, KEEP, or UNDECIDED");
        }
    }

    /**
     * A reviewer's decision: JOIN or KEEP. UNDECIDED is refused like any unknown value; a form is left
     * to the rules by deleting its decision.
     */
    static SplitWordDecision projectDecision(@Nullable String value) {
        if (value == null || value.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "decision is required: JOIN or KEEP");
        }
        try {
            return SplitWordDecision.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "decision must be JOIN or KEEP; DELETE the decision to leave the form to the rules");
        }
    }
}
