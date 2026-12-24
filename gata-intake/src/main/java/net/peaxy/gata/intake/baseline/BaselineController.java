package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.intake.baseline.BaselineBuildService.Accepted;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;
import java.util.UUID;

/**
 * A project's baseline indexes: its documents without GATA's enrichment, to measure what the
 * enrichment adds to retrieval.
 *
 * <pre>
 * POST   /api/v1/projects/{projectId}/baseline?levels=SIMPLE,STRUCTURE   builds what is missing or stale
 * GET    /api/v1/projects/{projectId}/baseline                           what is built, per run and level
 * DELETE /api/v1/projects/{projectId}/baseline?levels=SIMPLE             removes levels
 * </pre>
 *
 * <p>{@code levels} left out means every level. POST answers 202 once the build has started, with
 * the number of runs to build per level; 409 while a build of the project runs, without an ACTIVE
 * space, or when that space is another model's; 502 when the embedding server fails the canary
 * check; 503 when it is down.
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/baseline")
public class BaselineController {

    private final BaselineBuildService baselines;

    public BaselineController(BaselineBuildService baselines) {
        this.baselines = baselines;
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @PostMapping
    public ResponseEntity<Accepted> build(@PathVariable UUID projectId,
                                          @RequestParam(required = false) @Nullable Set<BaselineLevel> levels) {
        return ResponseEntity.accepted().body(baselines.start(projectId, levels));
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping
    public BaselineStatus status(@PathVariable UUID projectId) {
        return baselines.status(projectId);
    }

    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE)
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID projectId,
                       @RequestParam(required = false) @Nullable Set<BaselineLevel> levels) {
        baselines.delete(projectId, levels);
    }
}
