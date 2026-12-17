package net.peaxy.gata.chat.core.load;

import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.chat.core.files.FileStore;
import net.peaxy.gata.chat.core.files.ReleaseFiles;
import net.peaxy.gata.chat.core.store.LoadedRelease;
import net.peaxy.gata.chat.core.store.ReleaseStore;
import net.peaxy.gata.chat.core.store.StoredProject;
import net.peaxy.gata.core.embedding.Canary;
import net.peaxy.gata.core.embedding.CanaryResult;
import net.peaxy.gata.core.embedding.EmbeddingClient;
import net.peaxy.gata.core.embedding.EmbeddingSpec;
import net.peaxy.gata.core.release.EvaluationRecord;
import net.peaxy.gata.core.release.ManifestVerifier;
import net.peaxy.gata.core.release.ReleaseException;
import net.peaxy.gata.core.release.ReleaseManifest;
import net.peaxy.gata.core.release.ReleaseManifest.FileEntry;
import net.peaxy.gata.core.release.ReleasePackage;
import net.peaxy.gata.core.release.ReleaseValidator;
import net.peaxy.gata.core.release.SpaceInfo;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Turns a package file into the release a project's users search, in the order of release-format.md
 * section 8. The active release stays in service until the last step, and a failure before that step
 * leaves the install as it was.
 *
 * <p>One load runs at a time. Building indexes takes most of a machine's memory and cores, so two at
 * once would slow the users' questions and finish no sooner. The same lock covers removing a release,
 * because a load skips files that are already stored and a removal deletes files nobody uses.
 */
public final class LoadPipeline {

    private static final Logger LOG = LoggerFactory.getLogger(LoadPipeline.class);

    /**
     * @param channels         the channels this install accepts
     * @param evaluationMargin how far a score may fall below the baseline without a warning, 0 to 1
     * @param keepPrevious     loaded releases kept per project besides the active one, at least 1. The
     *                         one to roll back to always counts; the others are the newest
     */
    public record Settings(ReleaseValidator.Settings channels, double evaluationMargin, int keepPrevious) {

        public Settings {
            Objects.requireNonNull(channels, "channels");
            if (!(evaluationMargin >= 0 && evaluationMargin <= 1)) {
                throw new IllegalArgumentException("The evaluation margin must be between 0 and 1, not " + evaluationMargin);
            }
            if (keepPrevious < 1) {
                throw new IllegalArgumentException("At least one previous release is kept for rollback, not " + keepPrevious);
            }
        }
    }

    /**
     * What a finished load did.
     *
     * @param keyId      the key that signed the release; null when it is unsigned
     * @param evaluation null when the release has no evaluation set
     * @param removed    older releases removed to free their space
     */
    public record Report(LoadedRelease release, @Nullable String keyId, @Nullable EvaluationResult evaluation,
                         List<UUID> removed) {
    }

    private final ManifestVerifier verifier;
    private final ReleaseStore store;
    private final FileStore files;
    private final Function<EmbeddingSpec, EmbeddingClient> embeddings;
    private final Settings settings;
    private final ReentrantLock lock = new ReentrantLock();

    /** @param embeddings a client of the install's embedding server for a release's space; the pipeline closes it */
    public LoadPipeline(ManifestVerifier verifier, ReleaseStore store, FileStore files,
                        Function<EmbeddingSpec, EmbeddingClient> embeddings, Settings settings) {
        this.verifier = verifier;
        this.store = store;
        this.files = files;
        this.embeddings = embeddings;
        this.settings = settings;
    }

    /**
     * Loads a package and makes it its project's active release. Waits while another load runs.
     *
     * @param file     a local file nobody changes meanwhile: it is read several times after it was verified
     * @param progress called as each step starts
     * @throws ReleaseException the package or the embedding server does not pass; see {@link LoadFailure#of}
     */
    public Report load(Path file, Consumer<LoadStep> progress) throws IOException {
        lock.lock();
        try (ReleasePackage pkg = ReleasePackage.open(file)) {
            progress.accept(LoadStep.VERIFY);
            String keyId = verifier.verify(pkg).keyId();
            ReleaseManifest manifest = pkg.manifest();
            refuseLoaded(manifest); // before minutes of work the store would refuse at the end

            progress.accept(LoadStep.VALIDATE);
            ReleaseValidator.validate(pkg, settings.channels());

            try (EmbeddingClient client = embeddings.apply(manifest.embeddingSpace().spec())) {
                progress.accept(LoadStep.CANARIES);
                checkCanaries(client, manifest.embeddingSpace());
                return store(pkg, keyId, client, progress);
            }
        } finally {
            lock.unlock();
        }
    }

    private void refuseLoaded(ReleaseManifest manifest) {
        boolean loaded = store.releases(manifest.project().id()).stream().anyMatch(r -> r.id().equals(manifest.releaseId()));
        if (loaded) {
            throw new ChatException.Conflict("Release " + manifest.name() + " is already loaded");
        }
    }

    private static void checkCanaries(EmbeddingClient client, SpaceInfo space) {
        List<Canary> canaries = space.toCanaries();
        List<float[]> vectors = client.embedInputs(
                canaries.stream().map(c -> c.input(space.spec(), space.canaryQuerySpec())).toList());
        CanaryResult result = CanaryResult.compare(canaries, vectors, space.minCanaryCosine());
        if (!result.passed()) {
            throw new ReleaseException.CanaryFailed(result, space.minCanaryCosine());
        }
        LOG.info("The embedding server reproduces space {}: lowest canary cosine {}", space.name(), result.minCosine());
    }

    /** From here on something is written, so a failure takes it back. */
    private Report store(ReleasePackage pkg, @Nullable String keyId, EmbeddingClient client,
                         Consumer<LoadStep> progress) throws IOException {
        Set<String> added = new HashSet<>();
        LoadedRelease release = null;
        try {
            // Before the records, so a release that can be searched always has its files.
            progress.accept(LoadStep.FILES);
            copyFiles(pkg, added);
            progress.accept(LoadStep.STORE);
            release = store.load(pkg);
            EvaluationResult evaluation = null;
            if (pkg.manifest().evaluation() != null) {
                progress.accept(LoadStep.EVALUATE);
                evaluation = evaluate(pkg, release, client);
            }
            progress.accept(LoadStep.ACTIVATE);
            store.activate(release.id());
            LOG.info("Release {} is active", pkg.manifest().name());
            return new Report(release, keyId, evaluation, removeOld(release.projectId()));
        } catch (IOException | RuntimeException | Error e) {
            undo(release, added, e);
            throw e;
        }
    }

    private void copyFiles(ReleasePackage pkg, Set<String> added) {
        for (FileEntry file : ReleaseFiles.of(pkg.manifest())) {
            if (!added.contains(file.sha256()) && !files.contains(file.sha256())) {
                added.add(file.sha256()); // first, so a copy that fails halfway is deleted as well
                files.put(file.sha256(), file.size(), () -> pkg.open(file.path()));
            }
        }
        LOG.info("Stored {} new files of release {}", added.size(), pkg.manifest().name());
    }

    private EvaluationResult evaluate(ReleasePackage pkg, LoadedRelease release, EmbeddingClient client) throws IOException {
        List<EvaluationRecord> questions;
        try (Stream<EvaluationRecord> records = pkg.evaluation()) {
            questions = records.toList();
        }
        EvaluationResult result = new ReleaseEvaluation(store.index(release.id()), client, settings.evaluationMargin())
                .run(questions, Objects.requireNonNull(pkg.manifest().evaluation()).baseline());
        result.warnings().forEach(w -> LOG.warn("Release {} ranks below its baseline. {}", pkg.manifest().name(), w));
        return result;
    }

    private void undo(@Nullable LoadedRelease release, Set<String> added, Throwable cause) {
        try {
            if (release != null) {
                store.remove(release.id());
            }
            files.delete(added);
        } catch (RuntimeException e) {
            cause.addSuppressed(e);
        }
    }

    // ---------------------------------------------------------------- removing

    /**
     * Removes a loaded release and the files no other release uses.
     *
     * @throws ChatException.NotFound the release is not loaded
     * @throws ChatException.Conflict the release is active, or a load is running
     */
    public void remove(UUID releaseId) {
        if (!lock.tryLock()) {
            throw new ChatException.Conflict("A release is being loaded; remove this one when that has finished");
        }
        try {
            files.delete(store.remove(releaseId));
        } finally {
            lock.unlock();
        }
    }

    /** The new release is in service, so what goes wrong here is logged and does not fail its load. */
    private List<UUID> removeOld(UUID projectId) {
        try {
            StoredProject project = store.projects().stream().filter(p -> p.id().equals(projectId)).findFirst().orElseThrow();
            // Newest first, after the one to roll back to
            List<UUID> old = store.releases(projectId).stream().map(LoadedRelease::id)
                    .filter(id -> !id.equals(project.activeReleaseId()) && !id.equals(project.previousReleaseId()))
                    .skip(project.previousReleaseId() == null ? settings.keepPrevious() : settings.keepPrevious() - 1)
                    .toList();
            old.forEach(this::remove);
            return old;
        } catch (RuntimeException e) {
            LOG.warn("Older releases of project {} could not all be removed", projectId, e);
            return List.of();
        }
    }
}
