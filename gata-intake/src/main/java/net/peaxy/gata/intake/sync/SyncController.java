package net.peaxy.gata.intake.sync;

import jakarta.servlet.http.HttpServletRequest;
import net.peaxy.gata.core.release.Channel;
import net.peaxy.gata.intake.feedback.FeedbackImportService;
import net.peaxy.gata.intake.release.PackageResponses;
import net.peaxy.gata.intake.release.PublishedRelease;
import net.peaxy.gata.intake.release.ReleaseApiException;
import net.peaxy.gata.intake.release.ReleaseRepository;
import net.peaxy.gata.intake.release.ReleaseRow;
import net.peaxy.gata.intake.release.ReleaseService;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The sync API (claude/release-format.md section 9): a project's published releases and its
 * feedback, opened by that project's sync key only. A key used on another project's path gets 404,
 * so a key does not reveal which other projects exist.
 */
@RestController
@RequestMapping("/api/v1/sync/projects/{projectId}")
public class SyncController {

    private final ReleaseService releases;
    private final ReleaseRepository repository;
    private final FeedbackImportService feedback;

    public SyncController(ReleaseService releases, ReleaseRepository repository, FeedbackImportService feedback) {
        this.releases = releases;
        this.repository = repository;
        this.feedback = feedback;
    }

    /** Published releases by sequence, optionally of some channels and after a sequence. */
    @GetMapping("/releases")
    public List<PublishedRelease> list(@PathVariable UUID projectId, @AuthenticationPrincipal SyncPrincipal key,
                                  @RequestParam(required = false) Set<Channel> channel,
                                  @RequestParam(defaultValue = "0") int after) {
        own(key, projectId);
        return repository.listPublished(projectId, channel == null ? Set.of() : channel, after);
    }

    /** manifest.json byte for byte, with manifest.sig base64 in X-Gata-Signature: check before downloading. */
    @GetMapping("/releases/{releaseId}/manifest")
    public ResponseEntity<byte[]> manifest(@PathVariable UUID projectId, @PathVariable UUID releaseId,
                                           @AuthenticationPrincipal SyncPrincipal key) {
        published(key, projectId, releaseId);
        return PackageResponses.manifest(releases.manifest(releaseId));
    }

    @GetMapping("/releases/{releaseId}/package")
    public ResponseEntity<Resource> download(@PathVariable UUID projectId, @PathVariable UUID releaseId,
                                             @AuthenticationPrincipal SyncPrincipal key,
                                             @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
                                             @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        return PackageResponses.download(releases, published(key, projectId, releaseId), range, ifNoneMatch);
    }

    /** One feedback bundle as the body; refused when it is about another project's releases. */
    @PostMapping(value = "/feedback", consumes = {"application/zip", "application/octet-stream"})
    public FeedbackImportService.ImportResult feedback(@PathVariable UUID projectId,
                                                       @AuthenticationPrincipal SyncPrincipal key,
                                                       HttpServletRequest request) throws IOException {
        own(key, projectId);
        Path file = feedback.spool(request.getInputStream());
        try {
            return feedback.importBundle(file, FeedbackImportService.Arrival.SYNC, key.keyId(), projectId);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void own(SyncPrincipal key, UUID projectId) {
        if (!key.projectId().equals(projectId)) {
            throw new ReleaseApiException.ProjectNotFound(projectId);
        }
    }

    private ReleaseRow published(SyncPrincipal key, UUID projectId, UUID releaseId) {
        own(key, projectId);
        ReleaseRow row = repository.find(releaseId).orElseThrow(() -> new ReleaseApiException.NotFound(releaseId));
        if (!row.projectId().equals(projectId) || !row.status().equals("PUBLISHED")) {
            throw new ReleaseApiException.NotFound(releaseId);
        }
        return row;
    }
}
