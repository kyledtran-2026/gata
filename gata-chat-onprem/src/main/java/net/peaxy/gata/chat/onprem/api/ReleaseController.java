package net.peaxy.gata.chat.onprem.api;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.chat.core.load.LoadPipeline;
import net.peaxy.gata.chat.core.store.LoadedRelease;
import net.peaxy.gata.chat.core.store.ReleaseStore;
import net.peaxy.gata.chat.core.store.StoredProject;
import net.peaxy.gata.chat.onprem.access.Access;
import net.peaxy.gata.chat.onprem.load.LoadRunner;
import net.peaxy.gata.chat.onprem.load.ReleaseLoad;
import net.peaxy.gata.chat.onprem.load.ReleaseLoads;
import net.peaxy.gata.core.release.Channel;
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

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** For administrators: which releases are loaded, how loads went, and changing the release a project uses. */
@RestController
@RequestMapping("/api/v1")
public class ReleaseController {

    private static final int MAX_LOADS = 200;

    /**
     * @param name     customer/project/rN
     * @param active   whether the project's users search it
     * @param previous whether a rollback returns to it
     */
    public record Release(UUID id, String name, int sequence, Channel channel, Instant createdAt, Instant loadedAt,
                          boolean active, boolean previous) {

        static Release of(LoadedRelease release, StoredProject project) {
            var manifest = release.manifest();
            return new Release(release.id(), manifest.name().toString(), manifest.sequence(), manifest.channel(),
                    manifest.createdAt(), release.loadedAt(), release.id().equals(project.activeReleaseId()),
                    release.id().equals(project.previousReleaseId()));
        }
    }

    /** @param releases newest first */
    public record ProjectReleases(UUID projectId, String project, List<Release> releases) {
    }

    private final ReleaseStore store;
    private final LoadPipeline pipeline;
    private final LoadRunner runner;
    private final ReleaseLoads loads;

    public ReleaseController(ReleaseStore store, LoadPipeline pipeline, LoadRunner runner, ReleaseLoads loads) {
        this.store = store;
        this.pipeline = pipeline;
        this.runner = runner;
        this.loads = loads;
    }

    /**
     * Uploads a release package and loads it. The body is the {@code .gata.zip} file itself, not a form, so
     * a package of any size is written to disk as it arrives. Answers as soon as the package is received;
     * the Location header names the load to follow. When every check passes, the release becomes its
     * project's active one.
     */
    @Access(Access.Audience.ADMIN)
    @PostMapping(path = "/release-loads", consumes = {"application/zip", "application/octet-stream"})
    @RequestBody(required = true, content = @Content(mediaType = "application/zip",
            schema = @Schema(type = "string", format = "binary")))
    public ResponseEntity<ReleaseLoad> upload(InputStream body) throws IOException {
        ReleaseLoad load = runner.upload(body);
        return ResponseEntity.accepted().location(URI.create("/api/v1/release-loads/" + load.id())).body(load);
    }

    /** Attempts to load a package, newest first, with progress and the reason of a failure. */
    @Access(Access.Audience.ADMIN)
    @GetMapping("/release-loads")
    public List<ReleaseLoad> loads(@RequestParam(defaultValue = "50") int limit) {
        if (limit < 1 || limit > MAX_LOADS) {
            throw new ChatException.InvalidRequest("limit must be between 1 and " + MAX_LOADS);
        }
        return loads.newest(limit);
    }

    /** One attempt to load a package. */
    @Access(Access.Audience.ADMIN)
    @GetMapping("/release-loads/{id}")
    public ReleaseLoad load(@PathVariable UUID id) {
        return loads.get(id);
    }

    /** The loaded releases of every project. */
    @Access(Access.Audience.ADMIN)
    @GetMapping("/releases")
    public List<ProjectReleases> releases() {
        return store.projects().stream()
                .map(p -> new ProjectReleases(p.id(), p.name(),
                        store.releases(p.id()).stream().map(r -> Release.of(r, p)).toList()))
                .toList();
    }

    /** Returns a project to its previous release, which the answer describes. 409 when there is none. */
    @Access(Access.Audience.ADMIN)
    @PostMapping("/projects/{projectId}/rollback")
    public Release rollback(@PathVariable UUID projectId) {
        LoadedRelease now = store.rollback(projectId);
        StoredProject project = store.projects().stream().filter(p -> p.id().equals(projectId)).findFirst().orElseThrow();
        return Release.of(now, project);
    }

    /** Makes a loaded release the one its project's users search. */
    @Access(Access.Audience.ADMIN)
    @PostMapping("/releases/{releaseId}/activate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void activate(@PathVariable UUID releaseId) {
        store.activate(releaseId);
    }

    /** Removes a loaded release and the files only it uses. 409 when it is active or a load is running. */
    @Access(Access.Audience.ADMIN)
    @DeleteMapping("/releases/{releaseId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable UUID releaseId) {
        pipeline.remove(releaseId);
    }
}
