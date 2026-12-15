package net.peaxy.gata.intake.release;

import net.peaxy.gata.core.release.Channel;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Release administration, under the administrative API key. GATA-CHAT installs fetch published
 * releases through the sync API instead.
 */
@RestController
@RequestMapping("/api/v1")
public class ReleaseController {

    private final ReleaseService releases;

    public ReleaseController(ReleaseService releases) {
        this.releases = releases;
    }

    /** @param channel QA, VALIDATION or PRODUCTION */
    public record BuildRequest(String channel) {
    }

    public record RequiredRequest(boolean required) {
    }

    /** Starts a build; 202 with the BUILDING release. 409 names the documents that block it. */
    @PostMapping("/projects/{projectId}/releases")
    public ResponseEntity<ReleaseRow> build(@PathVariable UUID projectId, @RequestBody BuildRequest request) {
        Channel channel;
        try {
            channel = Channel.valueOf(request.channel() == null ? "" : request.channel().trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ReleaseApiException.Invalid("channel must be QA, VALIDATION or PRODUCTION, not " + request.channel());
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(releases.start(projectId, channel));
    }

    @GetMapping("/projects/{projectId}/releases")
    public List<ReleaseRow> list(@PathVariable UUID projectId) {
        return releases.list(projectId);
    }

    @GetMapping("/releases/{id}")
    public ReleaseRow get(@PathVariable UUID id) {
        return releases.get(id);
    }

    /** The manifest.json of a built release, as stored. */
    @GetMapping(value = "/releases/{id}/manifest", produces = MediaType.APPLICATION_JSON_VALUE)
    public String manifest(@PathVariable UUID id) {
        return releases.manifest(id);
    }

    /** The package, for sideloading. Its ETag is the package's SHA-256. */
    @GetMapping("/releases/{id}/package")
    public ResponseEntity<Resource> download(@PathVariable UUID id) {
        ReleaseRow row = releases.get(id);
        InputStreamResource body = new InputStreamResource(releases.openPackage(row));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .contentLength(row.packageSize())
                .eTag("\"" + row.packageSha256() + "\"")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(row.fileName()).build().toString())
                .body(body);
    }

    @PostMapping("/releases/{id}/publish")
    public ReleaseRow publish(@PathVariable UUID id) {
        return releases.publish(id);
    }

    @PostMapping("/releases/{id}/retire")
    public ReleaseRow retire(@PathVariable UUID id) {
        return releases.retire(id);
    }

    @DeleteMapping("/releases/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        releases.delete(id);
        return ResponseEntity.noContent().build();
    }

    /** Whether a release can be built without the document (false allows incomplete QA and VALIDATION releases). */
    @PutMapping("/documents/{documentId}/release-required")
    public ResponseEntity<Void> setRequired(@PathVariable UUID documentId, @RequestBody RequiredRequest request) {
        releases.setReleaseRequired(documentId, request.required());
        return ResponseEntity.noContent().build();
    }

    /** Stores the project's evaluation set (YAML or JSON, as the evaluate endpoint takes it). */
    @PutMapping(value = "/projects/{projectId}/evaluation-set",
            consumes = {MediaType.APPLICATION_JSON_VALUE, "application/yaml", "application/x-yaml", MediaType.TEXT_PLAIN_VALUE})
    public Map<String, Integer> putEvaluationSet(@PathVariable UUID projectId, @RequestBody String body) {
        return Map.of("questions", releases.putEvaluationSet(projectId, body));
    }
}
