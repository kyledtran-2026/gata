package local.kdt.gata.chunking;

import local.kdt.gata.chunking.SplitWordRepository.ProjectRow;
import local.kdt.gata.chunking.SplitWordRepository.RunRow;
import local.kdt.gata.extraction.structure.SplitWord;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * What step 30 did with hyphenated words, for review: per run, and per project over the documents'
 * active runs. Read-only; the decisions are made by {@code TextRepair}.
 */
@RestController
@RequestMapping("/api/v1")
public class SplitWordController {

    static final int MAX_LIMIT = 2000;

    private final SplitWordRepository repository;

    public SplitWordController(SplitWordRepository repository) {
        this.repository = repository;
    }

    /** {@code ?decision=JOIN|KEEP|UNDECIDED} to filter. */
    @GetMapping("/runs/{runId}/split-words")
    public List<RunRow> forRun(@PathVariable UUID runId, @RequestParam(required = false) @Nullable String decision) {
        if (!repository.runExists(runId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Run " + runId + " not found");
        }
        return repository.forRun(runId, decision(decision));
    }

    @GetMapping("/projects/{projectId}/split-words")
    public List<ProjectRow> forProject(@PathVariable UUID projectId,
                                       @RequestParam(required = false) @Nullable String decision,
                                       @RequestParam(defaultValue = "500") int limit) {
        if (!repository.projectActive(projectId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be between 1 and " + MAX_LIMIT);
        }
        return repository.forProject(projectId, decision(decision), limit);
    }

    private static @Nullable String decision(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return SplitWord.Decision.valueOf(value.strip().toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "decision must be JOIN, KEEP, or UNDECIDED");
        }
    }
}
