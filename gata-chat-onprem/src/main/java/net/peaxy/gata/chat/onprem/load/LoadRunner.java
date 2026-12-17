package net.peaxy.gata.chat.onprem.load;

import jakarta.annotation.PreDestroy;
import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.chat.core.load.LoadFailure;
import net.peaxy.gata.chat.core.load.LoadPipeline;
import net.peaxy.gata.chat.core.store.LoadedRelease;
import net.peaxy.gata.chat.core.store.ReleaseStore;
import net.peaxy.gata.chat.core.store.StoredProject;
import net.peaxy.gata.core.release.ReleaseException;
import net.peaxy.gata.core.release.ReleaseFormat;
import net.peaxy.gata.core.release.ReleaseManifest;
import net.peaxy.gata.core.release.ReleasePackage;
import net.peaxy.gata.core.util.Hashes;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

/**
 * Runs the load pipeline on package files and keeps the log. Both ways a package arrives, the sideload
 * folder and an upload, end here; the pipeline lets one load run at a time.
 */
@Component
@Order(3) // after the bucket exists, before the folder is searched
public class LoadRunner implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(LoadRunner.class);

    /** Brings the package to a local file, once the log has an entry for it. */
    @FunctionalInterface
    interface PackageFile {
        Path get() throws IOException;
    }

    private final LoadingProperties props;
    private final LoadPipeline pipeline;
    private final ReleaseStore store;
    private final ReleaseLoads loads;
    /** Uploads are answered at once and load here, in the order they arrived. */
    private final ExecutorService uploads =
            Executors.newSingleThreadExecutor(Thread.ofVirtual().name("upload-load").factory());

    /** The web server answers before the cleanup at startup, which would take an upload for a leftover. */
    private volatile boolean ready;

    public LoadRunner(LoadingProperties props, LoadPipeline pipeline, ReleaseStore store, ReleaseLoads loads) {
        this.props = props;
        this.pipeline = pipeline;
        this.store = store;
        this.loads = loads;
    }

    /**
     * Cleans up after a stop during a load. One that was cut off between storing and switching leaves a
     * complete release nobody activated. One that was loaded before the interrupted attempt began, such as
     * an older release whose package was uploaded again, stays. Files copied without a release stay in the bucket and are used
     * when the package loads again. Uploads that still waited are gone; their log entries say so.
     */
    @Override
    public void run(ApplicationArguments args) throws IOException {
        List<ReleaseLoads.Unfinished> unfinished = loads.interruptUnfinished();
        for (StoredProject project : unfinished.isEmpty() ? List.<StoredProject>of() : store.projects()) {
            for (LoadedRelease release : store.releases(project.id())) {
                UUID id = release.id();
                boolean cutOff = unfinished.stream()
                        .anyMatch(u -> u.releaseId().equals(id) && !release.loadedAt().isBefore(u.started()));
                if (cutOff && !id.equals(project.activeReleaseId()) && !id.equals(project.previousReleaseId())) {
                    pipeline.remove(id);
                    LOG.info("Removed release {}, whose load was interrupted", release.manifest().name());
                }
            }
        }
        Files.createDirectories(props.workDir());
        try (Stream<Path> left = Files.list(props.workDir())) {
            left.filter(f -> f.getFileName().toString().endsWith(ReleaseFormat.FILE_SUFFIX)).forEach(LoadRunner::delete);
        }
        ready = true;
    }

    @PreDestroy
    void stop() {
        uploads.shutdownNow();
    }

    /**
     * Receives a package and queues it. It is loaded whatever its sequence is: unlike a file that lies in
     * the folder, an upload is a decision.
     *
     * @return the log entry, to follow the load with
     * @throws ChatException.InvalidRequest the content is not a release package
     * @throws ChatException.Conflict       the application is still starting
     */
    public ReleaseLoad upload(InputStream content) throws IOException {
        if (!ready) {
            throw new ChatException.Conflict("GATA-CHAT is still starting; upload the package again in a moment");
        }
        Files.createDirectories(props.workDir());
        Path file = Files.createTempFile(props.workDir(), "upload-", ReleaseFormat.FILE_SUFFIX);
        try {
            Files.copy(content, file, StandardCopyOption.REPLACE_EXISTING);
            ReleaseManifest manifest;
            try (ReleasePackage pkg = ReleasePackage.open(file)) {
                manifest = pkg.manifest();
            } catch (ReleaseException e) {
                throw new ChatException.InvalidRequest("This is not a release package GATA-CHAT can read: " + e.getMessage());
            }
            ReleaseLoad entry = loads.get(loads.queued(manifest.name().fileName(), Hashes.sha256Hex(file), manifest));
            uploads.execute(() -> {
                try {
                    run(entry.id(), () -> file);
                } catch (RuntimeException e) {
                    LOG.error("The result of load {} could not be logged", entry.id(), e);
                }
            });
            return entry;
        } catch (IOException | RuntimeException e) {
            delete(file);
            throw e;
        }
    }

    /**
     * Loads a package now, after the loads that wait already.
     *
     * @param source gives a file of the caller's own, which is deleted afterwards
     * @return why the release was not loaded; null when it is active now
     */
    @Nullable LoadFailure load(String sha256, ReleaseManifest manifest, PackageFile source) {
        return run(loads.queued(manifest.name().fileName(), sha256, manifest), source);
    }

    private @Nullable LoadFailure run(UUID load, PackageFile source) {
        Path file = null;
        try {
            file = source.get();
            loads.succeeded(load, pipeline.load(file, step -> loads.step(load, step)));
            return null;
        } catch (IOException | RuntimeException e) {
            LoadFailure failure = LoadFailure.of(e);
            LOG.warn("Load {} failed ({})", load, failure, e);
            loads.failed(load, failure, failure == LoadFailure.INTERNAL ? "Unexpected error; see the server log"
                    : String.valueOf(e.getMessage()));
            return failure;
        } finally {
            if (file != null) {
                delete(file);
            }
        }
    }

    private static void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            LOG.warn("{} could not be deleted; the next start does it", file, e);
        }
    }
}
