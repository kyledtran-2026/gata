package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.chunking.SpacingDecisionRepository.DecisionRow;
import net.peaxy.gata.intake.chunking.SpacingDecisionService.DecideResult;
import net.peaxy.gata.intake.chunking.SpacingDecisionService.WordCandidate;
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
 * A project's readings of letter-spaced clauses: the chat model reads the clauses step 400 left
 * UNRESOLVED or AMBIGUOUS, a reviewer reads any clause, and the words the readings hold that no
 * dictionary knows are offered as project words.
 *
 * <p>Readings take effect the next time step 400 runs for a document: a new run
 * ({@code incrementRun=true}) or {@code POST /projects/{projectId}/refresh?fromStep=chunk}.
 */
@RestController
@RequestMapping("/api/v1")
public class SpacingDecisionController {

    static final int MAX_LIMIT = 2000;

    /** @param clause the clause as printed; @param reading the same clause with the spaces inside words removed */
    public record ReviewRequest(@Nullable String clause, @Nullable String reading) {
    }

    private final SpacingDecisionService decisions;

    public SpacingDecisionController(SpacingDecisionService decisions) {
        this.decisions = decisions;
    }

    /**
     * Asks the chat model to read open clauses, the most printed first, up to {@code limit} and
     * {@code gata.spacing-decisions.max-clauses}. Call again while {@code remaining} is above 0.
     * WRITE: the readings are stored.
     */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @PostMapping("/projects/{projectId}/spaced-clauses/decide")
    public DecideResult decide(@PathVariable UUID projectId, @RequestParam(defaultValue = "500") int limit) {
        return decisions.decide(projectId, limit(limit));
    }

    /** {@code ?source=MODEL|REVIEWER} to filter. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/spacing-decisions")
    public List<DecisionRow> list(@PathVariable UUID projectId, @RequestParam(required = false) @Nullable String source,
                                  @RequestParam(defaultValue = "500") int limit) {
        return decisions.decisions(projectId, source(source), limit(limit));
    }

    /** A reviewer's reading; replaces a model's. The clause goes in the body, since it holds any character. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @PutMapping("/projects/{projectId}/spacing-decisions")
    public DecisionRow review(@PathVariable UUID projectId, @RequestBody ReviewRequest request) {
        return decisions.review(projectId, request.clause(), request.reading());
    }

    /** Removes a reading, so the clause goes back to the repair (and is asked again by the next decide). */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @DeleteMapping("/projects/{projectId}/spacing-decisions/{decisionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID projectId, @PathVariable UUID decisionId) {
        decisions.delete(projectId, decisionId);
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/spacing-decisions/word-candidates")
    public List<WordCandidate> wordCandidates(@PathVariable UUID projectId) {
        return decisions.wordCandidates(projectId);
    }

    /** The chat server is down: readings of earlier batches are stored, call again later. */
    @ExceptionHandler(LlmException.Unavailable.class)
    ProblemDetail unavailable(LlmException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    static int limit(int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be 1 to " + MAX_LIMIT);
        }
        return limit;
    }

    static @Nullable SpacingDecisionSource source(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return SpacingDecisionSource.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "source must be MODEL or REVIEWER");
        }
    }
}
