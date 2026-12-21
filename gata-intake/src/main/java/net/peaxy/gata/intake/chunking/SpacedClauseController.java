package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.chunking.SpacedClauseRepository.FragmentRow;
import net.peaxy.gata.intake.chunking.SpacedClauseRepository.ProjectRow;
import net.peaxy.gata.intake.chunking.SpacedClauseRepository.RunRow;
import net.peaxy.gata.intake.extraction.structure.SpacedClause;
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

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Letter-spaced clauses: what step 400 did with them, per run and over a project's active runs, and
 * the pieces of unresolved clauses, most frequent first. A name or term among those pieces is added
 * to the project's words ({@code PUT /projects/{projectId}/words/{word}}) and takes effect the next
 * time step 400 runs for a document.
 */
@RestController
@RequestMapping("/api/v1")
public class SpacedClauseController {

    static final int MAX_LIMIT = 2000;

    private final SpacedClauseRepository repository;

    public SpacedClauseController(SpacedClauseRepository repository) {
        this.repository = repository;
    }

    /** {@code ?outcome=REPAIRED|AMBIGUOUS|UNRESOLVED} to filter. */
    @Access(type = ResourceType.RUN, param = "runId", level = Level.READ)
    @GetMapping("/runs/{runId}/spaced-clauses")
    public List<RunRow> forRun(@PathVariable UUID runId, @RequestParam(required = false) @Nullable String outcome,
                               @RequestParam(defaultValue = "500") int limit) {
        if (!repository.runExists(runId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Run " + runId + " not found");
        }
        return repository.forRun(runId, outcome(outcome), limit(limit));
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/spaced-clauses")
    public List<ProjectRow> forProject(@PathVariable UUID projectId,
                                       @RequestParam(required = false) @Nullable String outcome,
                                       @RequestParam(defaultValue = "500") int limit) {
        requireProject(projectId);
        return repository.forProject(projectId, outcome(outcome), limit(limit));
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/spaced-fragments")
    public List<FragmentRow> fragments(@PathVariable UUID projectId, @RequestParam(defaultValue = "200") int limit) {
        requireProject(projectId);
        return repository.fragments(projectId, limit(limit));
    }

    private void requireProject(UUID projectId) {
        if (!repository.projectActive(projectId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
        }
    }

    static @Nullable String outcome(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String code = value.strip().toUpperCase(Locale.ROOT);
        return Arrays.stream(SpacedClause.Outcome.values()).map(SpacedClause.Outcome::code)
                .filter(code::equals).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown outcome '" + value
                        + "'; one of " + Arrays.toString(SpacedClause.Outcome.values())));
    }

    static int limit(int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be 1 to " + MAX_LIMIT);
        }
        return limit;
    }
}
