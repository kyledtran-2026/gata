package net.peaxy.gata.intake.feedback;

import jakarta.servlet.http.HttpServletRequest;
import net.peaxy.gata.intake.release.ReleaseService;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.Access;
import net.peaxy.gata.intake.security.access.AccessGuard;
import net.peaxy.gata.intake.security.access.ResourceType;
import net.peaxy.gata.intake.security.access.Unscoped;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Sideloading feedback bundles and reading what a release's users thought, under admin API keys. */
@RestController
@RequestMapping("/api/v1")
@EnableConfigurationProperties(FeedbackProperties.class)
public class FeedbackController {

    private final FeedbackImportService feedback;
    private final ReleaseService releases;
    private final AccessGuard access;

    public FeedbackController(FeedbackImportService feedback, ReleaseService releases, AccessGuard access) {
        this.feedback = feedback;
        this.releases = releases;
        this.access = access;
    }

    /**
     * One bundle as the request body (application/zip). Sending it again changes nothing. The
     * bundle's project is known only once it is validated, so the write check runs inside the
     * import, before anything is stored: another customer's project is a 404, a read-only key a 403.
     */
    @Unscoped(level = Level.WRITE,
            reason = "the bundle's release decides the project; it is checked with AccessGuard before anything is stored")
    @PostMapping(value = "/feedback", consumes = {"application/zip", "application/octet-stream"})
    public FeedbackImportService.ImportResult upload(HttpServletRequest request) throws IOException {
        Path file = feedback.spool(request.getInputStream());
        try {
            return feedback.sideload(file, projectId -> access.requireProject(projectId, Level.WRITE));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Access(type = ResourceType.RELEASE, param = "id", level = Level.READ)
    @GetMapping("/releases/{id}/feedback/summary")
    public FeedbackRepository.Summary summary(@PathVariable UUID id) {
        releases.get(id);
        return feedback.summary(id);
    }
}
