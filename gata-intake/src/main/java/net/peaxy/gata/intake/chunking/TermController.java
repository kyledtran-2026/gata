package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.chunking.RunTermRepository.ProjectRow;
import net.peaxy.gata.intake.chunking.RunTermRepository.RunRow;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

/**
 * The acronyms documents define, as step 400 harvested them: per run, and as a project's glossary
 * over its documents' active runs.
 */
@RestController
@RequestMapping("/api/v1")
public class TermController {

    static final int MAX_LIMIT = 5000;

    private final RunTermRepository repository;

    public TermController(RunTermRepository repository) {
        this.repository = repository;
    }

    @Access(type = ResourceType.RUN, param = "runId", level = Level.READ)
    @GetMapping("/runs/{runId}/terms")
    public List<RunRow> forRun(@PathVariable UUID runId) {
        if (!repository.runExists(runId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Run " + runId + " not found");
        }
        return repository.forRun(runId);
    }

    /** {@code ?q=} matches the short or the long form, case ignored. */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/terms")
    public List<ProjectRow> forProject(@PathVariable UUID projectId, @RequestParam(required = false) @Nullable String q,
                                       @RequestParam(defaultValue = "1000") int limit) {
        if (!repository.projectActive(projectId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be 1 to " + MAX_LIMIT);
        }
        return repository.forProject(projectId, q == null || q.isBlank() ? null : q.strip(), limit);
    }
}
