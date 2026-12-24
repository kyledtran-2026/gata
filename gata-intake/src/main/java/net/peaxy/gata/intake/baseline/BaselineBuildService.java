package net.peaxy.gata.intake.baseline;

import jakarta.annotation.PreDestroy;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.baseline.BaselineIndexer.Index;
import net.peaxy.gata.intake.baseline.BaselineIndexer.Source;
import net.peaxy.gata.intake.baseline.BaselineRepository.NewBuild;
import net.peaxy.gata.intake.baseline.BaselineStatus.Problem;
import net.peaxy.gata.intake.baseline.BaselineStatus.Report;
import net.peaxy.gata.intake.embedding.EmbeddingProperties;
import net.peaxy.gata.intake.embedding.EmbeddingService;
import net.peaxy.gata.intake.embedding.space.CheckContext;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceException;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.UnaryOperator;

/**
 * Builds the baseline indexes of a project's active runs (claude/baseline-search-plan.md).
 *
 * <p>A request checks what is missing or stale and that the embedding server still makes the space's
 * vectors, then the build runs on a virtual thread, one per project at a time ({@link BaselineLock}).
 * Each level of a run is stored on its own, so a build that stops keeps what it finished and the
 * next one takes up the rest.
 */
@Service
public class BaselineBuildService {

    private static final Logger LOG = LoggerFactory.getLogger(BaselineBuildService.class);

    /**
     * @param runs    active runs of the project
     * @param toBuild levels missing or stale among them, for the levels asked for; all 0 when nothing
     *                needs building
     */
    public record Accepted(UUID projectId, int runs, Map<BaselineLevel, Integer> toBuild) {
    }

    private record Work(BaselineRun run, List<BaselineLevel> levels) {
    }

    private final BaselineRepository repository;
    private final BaselineIndexer indexer;
    private final BaselineLock locks;
    private final EmbeddingSpaceService spaces;
    private final EmbeddingService embeddings;
    private final int batchSize;
    private final ExecutorService executor;
    private final Map<UUID, Report> reports = new ConcurrentHashMap<>();

    /** The constructor Spring uses; {@code @Autowired} because a second one exists for tests. */
    @Autowired
    public BaselineBuildService(BaselineRepository repository, BaselineIndexer indexer, BaselineLock locks,
                                EmbeddingSpaceService spaces, EmbeddingService embeddings, EmbeddingProperties props) {
        this(repository, indexer, locks, spaces, embeddings, props.batchSize(),
                Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("gata-baseline-", 0).factory()));
    }

    /** For tests: an executor they can run in the calling thread. */
    BaselineBuildService(BaselineRepository repository, BaselineIndexer indexer, BaselineLock locks,
                         EmbeddingSpaceService spaces, EmbeddingService embeddings, int batchSize,
                         ExecutorService executor) {
        this.repository = repository;
        this.indexer = indexer;
        this.locks = locks;
        this.spaces = spaces;
        this.embeddings = embeddings;
        this.batchSize = batchSize;
        this.executor = executor;
    }

    /** Interrupts running builds; what they stored stays, and their locks go with their connections. */
    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }

    // ---------------------------------------------------------------- requests

    /**
     * Starts building what is missing or stale and returns at once.
     *
     * @param levels null for every level
     * @throws BaselineException.Busy   while a build of the project runs
     * @throws EmbeddingSpaceException  when the ACTIVE space is another model's than the configured one,
     *                                  or the server no longer makes its vectors
     * @throws LlmException             when the embedding server is down
     */
    public Accepted start(UUID projectId, @Nullable Set<BaselineLevel> levels) {
        Set<BaselineLevel> wanted = levels(levels);
        BaselineLock.Held lock = locks.tryAcquire(projectId).orElseThrow(() -> new BaselineException.Busy(projectId));
        boolean handedOver = false;
        try {
            EmbeddingSpace space = spaces.activeSpace().orElseThrow(BaselineException.NoActiveSpace::new);
            List<BaselineRun> runs = repository.activeRuns(projectId);
            List<Work> work = work(projectId, runs, wanted, space);
            Map<BaselineLevel, Integer> toBuild = new EnumMap<>(BaselineLevel.class);
            wanted.forEach(l -> toBuild.put(l, (int) work.stream().filter(w -> w.levels().contains(l)).count()));
            if (!work.isEmpty()) {
                spaces.requirePassingCheck(space.id(), CheckContext.BACKFILL);
                reports.put(projectId, Report.started(toBuild.values().stream().mapToInt(Integer::intValue).sum()));
                executor.execute(() -> build(projectId, space, work, lock));
                handedOver = true;
            }
            return new Accepted(projectId, runs.size(), toBuild);
        } finally {
            if (!handedOver) {
                lock.close();
            }
        }
    }

    public BaselineStatus status(UUID projectId) {
        EmbeddingSpace space = spaces.activeSpace().orElse(null);
        Map<UUID, Map<BaselineLevel, BaselineBuild>> builds = builds(projectId);
        List<BaselineStatus.Run> runs = repository.activeRuns(projectId).stream()
                .map(run -> {
                    Map<BaselineLevel, BaselineStatus.Level> levels = new EnumMap<>(BaselineLevel.class);
                    for (BaselineLevel level : BaselineLevel.values()) {
                        BaselineBuild b = builds.getOrDefault(run.runId(), Map.of()).get(level);
                        levels.put(level, b == null ? BaselineStatus.Level.MISSING
                                : BaselineStatus.Level.of(b, staleReason(b, run, space)));
                    }
                    return new BaselineStatus.Run(run.documentId(), run.filename(), run.runId(), run.notBuildable(), levels);
                })
                .toList();
        return new BaselineStatus(projectId, locks.isHeld(projectId), space == null ? null : space.id(),
                reports.get(projectId), runs);
    }

    /** @param levels null for every level */
    public void delete(UUID projectId, @Nullable Set<BaselineLevel> levels) {
        Set<BaselineLevel> wanted = levels(levels);
        // Under the lock, so a running build cannot store a level again right after it was deleted.
        try (BaselineLock.Held ignored = locks.tryAcquire(projectId)
                .orElseThrow(() -> new BaselineException.Busy(projectId))) {
            repository.delete(projectId, wanted);
        }
        LOG.info("Project {}: deleted baselines {}", projectId, wanted);
    }

    private static Set<BaselineLevel> levels(@Nullable Set<BaselineLevel> levels) {
        if (levels == null) {
            return EnumSet.allOf(BaselineLevel.class);
        }
        if (levels.isEmpty()) {
            throw new BaselineException.NoLevels();
        }
        return EnumSet.copyOf(levels);
    }

    // ---------------------------------------------------------------- what needs building

    private List<Work> work(UUID projectId, List<BaselineRun> runs, Set<BaselineLevel> wanted, EmbeddingSpace space) {
        Map<UUID, Map<BaselineLevel, BaselineBuild>> builds = builds(projectId);
        List<Work> work = new ArrayList<>();
        for (BaselineRun run : runs) {
            if (run.notBuildable() != null) {
                continue;
            }
            Map<BaselineLevel, BaselineBuild> of = builds.getOrDefault(run.runId(), Map.of());
            List<BaselineLevel> levels = wanted.stream()
                    .filter(l -> of.get(l) == null || staleReason(of.get(l), run, space) != null)
                    .toList();
            if (!levels.isEmpty()) {
                work.add(new Work(run, levels));
            }
        }
        return work;
    }

    private Map<UUID, Map<BaselineLevel, BaselineBuild>> builds(UUID projectId) {
        Map<UUID, Map<BaselineLevel, BaselineBuild>> builds = new HashMap<>();
        repository.builds(projectId).forEach(b ->
                builds.computeIfAbsent(b.runId(), k -> new EnumMap<>(BaselineLevel.class)).put(b.level(), b));
        return builds;
    }

    private @Nullable String staleReason(BaselineBuild build, BaselineRun run, @Nullable EmbeddingSpace space) {
        if (space == null) {
            return build.staleReason(null, null, run.completedAt());
        }
        BaselineRecipe current = switch (build.level()) {
            case SIMPLE -> indexer.simpleRecipe(space);
            case STRUCTURE -> run.profile() == null ? null : BaselineRecipe.structure(run.profile());
        };
        return build.staleReason(space.id(), current, run.completedAt());
    }

    // ---------------------------------------------------------------- building

    private void build(UUID projectId, EmbeddingSpace space, List<Work> work, BaselineLock.Held lock) {
        try (lock) {
            for (Work w : work) {
                buildRun(projectId, space, w);
            }
        } catch (LlmException.Unavailable e) {
            update(projectId, r -> r.stoppedBy("Embedding server unavailable: " + e.getMessage()));
        } catch (CancellationException e) {
            update(projectId, r -> r.stoppedBy("GATA was shutting down"));
        } catch (RuntimeException e) {
            LOG.error("Project {}: baseline build failed", projectId, e);
            update(projectId, r -> r.stoppedBy(message(e)));
        } finally {
            update(projectId, Report::finished);
            Report r = reports.get(projectId);
            LOG.info("Project {}: {} of {} baseline levels built, {} chunks, {} vectors embedded, {} reused, {} tokens,"
                            + " {} problems{}", projectId, r.built(), r.toBuild(), r.chunks(), r.embedded(), r.reused(),
                    r.inputTokens(), r.problems().size(), r.stopped() == null ? "" : "; stopped: " + r.stopped());
        }
    }

    /** One run: a problem with it is reported and the build goes on; only the server or a shutdown stops it. */
    private void buildRun(UUID projectId, EmbeddingSpace space, Work w) {
        checkNotStopped();
        Source source;
        try {
            source = indexer.read(w.run());
        } catch (RuntimeException e) {
            checkNotStopped(); // an interrupted read fails like an unreadable one
            w.levels().forEach(level -> problem(projectId, w.run(), level, e));
            return;
        }
        for (BaselineLevel level : w.levels()) {
            try {
                BaselineBuild built = store(w.run(), level, indexer.index(source, level, space), space);
                update(projectId, r -> r.plus(built));
            } catch (LlmException.Unavailable | CancellationException e) {
                throw e;
            } catch (RuntimeException e) {
                checkNotStopped();
                problem(projectId, w.run(), level, e);
            }
        }
    }

    /**
     * Embeds the texts the document has no baseline vector of, each once, then stores the level.
     * The model is called before the transaction, so a slow server holds no locks.
     */
    private BaselineBuild store(BaselineRun run, BaselineLevel level, Index index, EmbeddingSpace space) {
        Set<String> stored = index.drafts().isEmpty() ? Set.of() : repository.embeddedHashes(run.documentId(), space.id());
        Map<String, BaselineDraft> missing = new LinkedHashMap<>();
        for (BaselineDraft d : index.drafts()) {
            String sha = d.embedSha256();
            if (!stored.contains(sha)) {
                missing.putIfAbsent(sha, d);
            }
        }
        Map<String, float[]> vectors = new LinkedHashMap<>();
        List<Map.Entry<String, BaselineDraft>> todo = List.copyOf(missing.entrySet());
        for (int from = 0; from < todo.size(); from += batchSize) {
            checkNotStopped();
            var batch = todo.subList(from, Math.min(from + batchSize, todo.size()));
            List<float[]> made = embeddings.embedInputs(batch.stream()
                    .map(e -> space.spec().documentInput(e.getValue().embedText())).toList());
            for (int i = 0; i < batch.size(); i++) {
                vectors.put(batch.get(i).getKey(), made.get(i));
            }
        }
        long inputTokens = missing.values().stream().mapToLong(BaselineDraft::tokenCount).sum();
        BaselineBuild built = repository.replace(new NewBuild(run, level, space.id(), index.recipe(), index.drafts(),
                Collections.unmodifiableMap(vectors), inputTokens));
        LOG.info("Run {} ({}): baseline {} has {} chunks, {} vectors embedded, {} reused", run.runId(), run.filename(),
                level, built.chunks(), built.embedded(), built.reused());
        return built;
    }

    private static void checkNotStopped() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Interrupted");
        }
    }

    private void problem(UUID projectId, BaselineRun run, BaselineLevel level, RuntimeException e) {
        LOG.warn("Run {} ({}): baseline {} not built", run.runId(), run.filename(), level, e);
        update(projectId, r -> r.plus(new Problem(run.documentId(), run.filename(), run.runId(), level, message(e))));
    }

    private static String message(RuntimeException e) {
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }

    private void update(UUID projectId, UnaryOperator<Report> change) {
        reports.computeIfPresent(projectId, (id, r) -> change.apply(r));
    }
}
