package net.peaxy.gata.intake.feedback;

import jakarta.servlet.http.HttpServletRequest;
import net.peaxy.gata.intake.release.ReleaseService;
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

/** Sideloading feedback bundles and reading what a release's users thought, under the administrative API key. */
@RestController
@RequestMapping("/api/v1")
@EnableConfigurationProperties(FeedbackProperties.class)
public class FeedbackController {

    private final FeedbackImportService feedback;
    private final ReleaseService releases;

    public FeedbackController(FeedbackImportService feedback, ReleaseService releases) {
        this.feedback = feedback;
        this.releases = releases;
    }

    /** One bundle as the request body (application/zip). Sending it again changes nothing. */
    @PostMapping(value = "/feedback", consumes = {"application/zip", "application/octet-stream"})
    public FeedbackImportService.ImportResult upload(HttpServletRequest request) throws IOException {
        Path file = feedback.spool(request.getInputStream());
        try {
            return feedback.importBundle(file, FeedbackImportService.Arrival.SIDELOAD, null, null);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @GetMapping("/releases/{id}/feedback/summary")
    public FeedbackRepository.Summary summary(@PathVariable UUID id) {
        releases.get(id);
        return feedback.summary(id);
    }
}
