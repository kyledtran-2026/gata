package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.ingestion.IngestionRepository;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.ResourceType;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

/**
 * The fit report of a project: how well its documents fit the profiles their runs used, and
 * whether a learning session is worth starting. Reading only; a person starts the session.
 */
@RestController
@RequestMapping("/api/v1")
public class ExtractionFitController {

    private final ExtractionFitRepository fits;
    private final LearningSessionRepository sessions;
    private final IngestionRepository projects;
    private final LearningProperties props;

    public ExtractionFitController(ExtractionFitRepository fits, LearningSessionRepository sessions,
                                   IngestionRepository projects, LearningProperties props) {
        this.fits = fits;
        this.sessions = sessions;
        this.projects = projects;
        this.props = props;
    }

    /** @param since only runs completed at or after this instant ({@code 2026-12-01T00:00:00Z}); all when left out */
    @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.READ)
    @GetMapping("/projects/{projectId}/extraction-fit")
    public ExtractionFit fit(@PathVariable UUID projectId, @RequestParam(required = false) @Nullable Instant since) {
        if (projects.findActiveProject(projectId).isEmpty()) {
            throw LearningException.NotFound.project(projectId);
        }
        UUID open = sessions.findOpen(projectId).map(LearningSession::id).orElse(null);
        return ExtractionFit.of(projectId, since, fits.rows(projectId, since), props.fit(), open);
    }
}
