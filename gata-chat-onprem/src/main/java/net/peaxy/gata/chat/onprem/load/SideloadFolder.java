package net.peaxy.gata.chat.onprem.load;

import jakarta.annotation.PreDestroy;
import net.peaxy.gata.chat.core.load.LoadFailure;
import net.peaxy.gata.chat.core.store.ReleaseStore;
import net.peaxy.gata.chat.core.store.StoredProject;
import net.peaxy.gata.core.release.ReleaseException;
import net.peaxy.gata.core.release.ReleaseFormat;
import net.peaxy.gata.core.release.ReleaseManifest;
import net.peaxy.gata.core.release.ReleasePackage;
import net.peaxy.gata.core.release.source.DirectoryReleaseSource;
import net.peaxy.gata.core.release.source.ReleaseRef;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Loads the packages an administrator puts into the sideload folder, and never changes the folder.
 *
 * <p>Of each project the newest package is loaded, when it is newer than the active release. A package
 * that was active before is not loaded again: after a rollback it is still in the folder, and must not
 * bring back the release the administrator took out of service.
 *
 * <p>A package that was refused is left alone until it has been out of the folder for a while, or the
 * application restarts. Only when a server did not answer is it tried again by itself.
 */
@Component
@Order(4) // after LoadRunner has cleaned up
public class SideloadFolder implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(SideloadFolder.class);

    /** What changes when a file is replaced or still being copied. */
    private record FileState(long size, FileTime modified) {
    }

    private record Candidate(ReleaseRef ref, ReleaseManifest manifest) {
    }

    private final LoadingProperties props;
    private final LoadRunner runner;
    private final ReleaseStore store;
    private final ReleaseLoads loads;
    /** One thread: a scan waits for the load it started. */
    private final ScheduledExecutorService scans =
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("sideload").factory());

    private Map<Path, FileState> lastSeen = Map.of();
    private @Nullable Map<Path, FileState> handled;
    /** SHA-256 of the packages in the folder that were refused. */
    private final Set<String> refused = new HashSet<>();
    private Instant retryAt = Instant.MIN;

    public SideloadFolder(LoadingProperties props, LoadRunner runner, ReleaseStore store, ReleaseLoads loads) {
        this.props = props;
        this.runner = runner;
        this.store = store;
        this.loads = loads;
    }

    @Override
    public void run(ApplicationArguments args) {
        Path folder = props.folder();
        if (folder == null) {
            LOG.info("No sideload folder is set (GATA_CHAT_RELEASE_FOLDER); releases arrive by upload only");
            return;
        }
        LOG.info("Loading releases from {}", folder.toAbsolutePath());
        scans.scheduleWithFixedDelay(() -> scanSafely(folder), 0, props.scanInterval().toMillis(), TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stop() {
        scans.shutdownNow();
    }

    /** An exception would end the schedule. */
    private void scanSafely(Path folder) {
        try {
            scan(folder);
        } catch (IOException | RuntimeException e) {
            LOG.warn("The sideload folder could not be processed; trying again at the next scan", e);
        }
    }

    /** One look at the folder. Files count once they are unchanged since the last look, so a copy can finish. */
    void scan(Path folder) throws IOException {
        Map<Path, FileState> now = look(folder);
        boolean stable = now.equals(lastSeen);
        lastSeen = now;
        // Listing the packages reads every one of them completely, so it happens only when something changed.
        if (!stable || now.equals(handled) || Instant.now().isBefore(retryAt)) {
            return;
        }
        if (loadNewest(folder)) {
            handled = now;
        } else {
            retryAt = Instant.now().plus(props.retryInterval());
        }
    }

    private static Map<Path, FileState> look(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            return Map.of(); // a USB drive or network share can be away for a while
        }
        Map<Path, FileState> files = new HashMap<>();
        try (Stream<Path> entries = Files.list(folder)) {
            for (Path file : entries.filter(f -> f.getFileName().toString().endsWith(ReleaseFormat.FILE_SUFFIX)).toList()) {
                BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
                files.put(file, new FileState(attributes.size(), attributes.lastModifiedTime()));
            }
        }
        return files;
    }

    /** @return false when a package should be tried again later */
    private boolean loadNewest(Path folder) throws IOException {
        DirectoryReleaseSource source = new DirectoryReleaseSource(folder);
        List<ReleaseRef> offered = source.available();
        refused.retainAll(offered.stream().map(ReleaseRef::sha256).toList());

        Map<UUID, List<Candidate>> byProject = new HashMap<>();
        for (ReleaseRef ref : offered) {
            Candidate candidate = candidate(folder, ref);
            if (candidate != null) {
                byProject.computeIfAbsent(candidate.manifest().project().id(), p -> new ArrayList<>()).add(candidate);
            }
        }
        boolean done = true;
        for (List<Candidate> candidates : byProject.values()) {
            // When the newest one is refused, the next may still be newer than what is active.
            candidates.sort(Comparator.comparingInt((Candidate c) -> c.ref().sequence()).reversed());
            for (Candidate candidate : candidates) {
                ReleaseRef ref = candidate.ref();
                // From a copy nobody else writes to: what was verified is then what is loaded.
                LoadFailure failure = runner.load(ref.sha256(), candidate.manifest(), () -> source.fetch(ref, props.workDir()));
                if (failure == null) {
                    break;
                }
                if (failure.isTransient()) {
                    done = false;
                    break;
                }
                refused.add(ref.sha256());
            }
        }
        return done;
    }

    private @Nullable Candidate candidate(Path folder, ReleaseRef ref) throws IOException {
        if (refused.contains(ref.sha256()) || loads.succeeded(ref.sha256())) {
            return null;
        }
        Path file = folder.resolve(ref.fileName());
        if (!Files.isRegularFile(file)) {
            LOG.warn("Release {} is in the folder under another file name. Name it {} to load it", ref.name(), ref.fileName());
            return null;
        }
        ReleaseManifest manifest;
        try (ReleasePackage pkg = ReleasePackage.open(file)) {
            manifest = pkg.manifest();
        } catch (ReleaseException e) {
            LOG.warn("Skipping {}: {}", ref.fileName(), e.getMessage());
            return null;
        }
        return ref.sequence() > activeSequence(manifest.project().id()) ? new Candidate(ref, manifest) : null;
    }

    private int activeSequence(UUID projectId) {
        for (StoredProject project : store.projects()) {
            if (project.id().equals(projectId)) {
                return store.releases(projectId).stream().filter(r -> r.id().equals(project.activeReleaseId()))
                        .mapToInt(r -> r.manifest().sequence()).findFirst().orElse(0);
            }
        }
        return 0;
    }
}
