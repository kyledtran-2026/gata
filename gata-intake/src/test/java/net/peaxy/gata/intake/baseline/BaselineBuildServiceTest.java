package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.baseline.BaselineBuildService.Accepted;
import net.peaxy.gata.intake.baseline.BaselineStatus.Report;
import net.peaxy.gata.intake.embedding.EmbeddingService;
import net.peaxy.gata.intake.embedding.space.CheckContext;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceException;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceRepository.CheckRow;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static net.peaxy.gata.intake.baseline.BaselineFixtures.PROJECT;
import static net.peaxy.gata.intake.baseline.BaselineFixtures.draft;
import static net.peaxy.gata.intake.baseline.BaselineFixtures.run;
import static net.peaxy.gata.intake.baseline.BaselineFixtures.space;
import static net.peaxy.gata.intake.baseline.BaselineLevel.SIMPLE;
import static net.peaxy.gata.intake.baseline.BaselineLevel.STRUCTURE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a build request takes on, skips and reports, against in-memory parts and with the build in
 * the calling thread. The SQL is BaselineRepositoryTest's.
 */
class BaselineBuildServiceTest {

    private static final int BATCH = 2;

    private final Store store = new Store();
    private final Indexer indexer = new Indexer();
    private final Lock lock = new Lock();
    private final Spaces spaces = new Spaces();
    private final Embeddings embeddings = new Embeddings();
    private final BaselineBuildService service =
            new BaselineBuildService(store, indexer, lock, spaces, embeddings, BATCH, inline());

    @Test
    void bothLevelsAreBuiltAndASharedTextIsEmbeddedOnce() {
        store.runs.add(run(1));
        indexer.texts.put(SIMPLE, List.of("shared", "simple", "simple"));
        indexer.texts.put(STRUCTURE, List.of("shared", "structure"));

        Accepted accepted = service.start(PROJECT, null);

        assertEquals(new Accepted(PROJECT, 1, Map.of(SIMPLE, 1, STRUCTURE, 1)), accepted);
        Report report = service.status(PROJECT).lastBuild();
        assertEquals(2, report.built());
        assertEquals(5, report.chunks());
        assertEquals(3, report.embedded(), "shared, simple and structure, each once");
        assertEquals(2, report.reused());
        assertEquals(30, report.inputTokens());
        assertNotNull(report.finishedAt());
        assertNull(report.stopped());
        assertEquals(List.of("shared", "simple", "structure"), embeddings.inputs);
        assertFalse(lock.held);
    }

    @Test
    void requestsHoldAtMostABatch() {
        store.runs.add(run(1));
        indexer.texts.put(SIMPLE, List.of("a", "b", "c", "d", "e"));

        service.start(PROJECT, Set.of(SIMPLE));

        assertEquals(List.of(2, 2, 1), embeddings.batches);
    }

    @Test
    void aSecondBuildChangesNothingAndCallsNoModel() {
        store.runs.add(run(1));
        service.start(PROJECT, null);
        int inputs = embeddings.inputs.size();

        Accepted again = service.start(PROJECT, null);

        assertEquals(Map.of(SIMPLE, 0, STRUCTURE, 0), again.toBuild());
        assertEquals(1, spaces.checks, "no canary check without anything to build");
        assertEquals(inputs, embeddings.inputs.size());
        assertEquals(2, store.replaced);
        assertFalse(lock.held);
    }

    @Test
    void onlyTheStaleLevelIsRebuilt() {
        store.runs.add(run(1));
        service.start(PROJECT, null);
        indexer.simple = new SimpleChunker.Settings(300, 45);

        assertTrue(service.status(PROJECT).runs().getFirst().levels().get(SIMPLE).stale());
        assertFalse(service.status(PROJECT).runs().getFirst().levels().get(STRUCTURE).stale());
        Accepted accepted = service.start(PROJECT, null);

        assertEquals(Map.of(SIMPLE, 1, STRUCTURE, 0), accepted.toBuild());
        assertFalse(service.status(PROJECT).runs().getFirst().levels().get(SIMPLE).stale());
        assertEquals(0, service.status(PROJECT).lastBuild().embedded(), "its texts did not change");
    }

    @Test
    void imagesAndRunsBeingRefreshedAreNamedNotBuilt() {
        store.runs.add(run(1, "image/png", BaselineFixtures.COMPLETED));
        store.runs.add(run(2, "application/pdf", null));

        Accepted accepted = service.start(PROJECT, null);

        assertEquals(new Accepted(PROJECT, 2, Map.of(SIMPLE, 0, STRUCTURE, 0)), accepted);
        List<BaselineStatus.Run> runs = service.status(PROJECT).runs();
        assertTrue(runs.get(0).note().contains("image"));
        assertTrue(runs.get(1).note().contains("refreshed"));
        assertFalse(runs.get(0).levels().get(SIMPLE).built());
    }

    @Test
    void aRunThatCannotBeReadIsReportedAndTheOthersAreBuilt() {
        store.runs.addAll(List.of(run(1), run(2)));
        indexer.unreadable.add(run(1).runId());

        service.start(PROJECT, null);

        Report report = service.status(PROJECT).lastBuild();
        assertEquals(2, report.built());
        assertEquals(List.of(SIMPLE, STRUCTURE), report.problems().stream().map(BaselineStatus.Problem::level).toList());
        assertEquals("No content list", report.problems().getFirst().message());
        assertEquals(Map.of(SIMPLE, 1, STRUCTURE, 1), service.start(PROJECT, null).toBuild(), "tried again next time");
    }

    @Test
    void aServerThatGoesDownStopsTheBuildAndWhatIsStoredStays() {
        store.runs.addAll(List.of(run(1), run(2)));
        indexer.texts.put(SIMPLE, List.of("one"));
        indexer.texts.put(STRUCTURE, List.of("two"));
        embeddings.failAfter = 1;

        service.start(PROJECT, null);

        Report report = service.status(PROJECT).lastBuild();
        assertEquals(1, report.built());
        assertTrue(report.stopped().contains("unavailable"));
        assertNotNull(report.finishedAt());
        assertFalse(lock.held);

        embeddings.failAfter = Integer.MAX_VALUE;
        assertEquals(Map.of(SIMPLE, 1, STRUCTURE, 2), service.start(PROJECT, null).toBuild());
    }

    @Test
    void aSecondRequestOrADeleteWhileOneBuildsIsRefused() {
        store.runs.add(run(1));
        lock.held = true;

        assertThrows(BaselineException.Busy.class, () -> service.start(PROJECT, null));
        assertThrows(BaselineException.Busy.class, () -> service.delete(PROJECT, null));
        assertTrue(service.status(PROJECT).building());
        assertEquals(0, store.replaced);
        assertTrue(store.deleted.isEmpty());
    }

    @Test
    void aServerThatFailsTheCanaryCheckBuildsNothingAndLeavesNoLock() {
        store.runs.add(run(1));
        spaces.served = false;

        assertThrows(EmbeddingSpaceException.InvalidState.class, () -> service.start(PROJECT, null));
        assertFalse(lock.held);
        assertNull(service.status(PROJECT).lastBuild());
    }

    @Test
    void withoutAnActiveSpaceNothingIsBuiltAndBuildsAreStale() {
        store.runs.add(run(1));
        service.start(PROJECT, null);
        spaces.active = null;

        assertThrows(BaselineException.NoActiveSpace.class, () -> service.start(PROJECT, null));
        assertFalse(lock.held);
        BaselineStatus status = service.status(PROJECT);
        assertNull(status.spaceId());
        assertTrue(status.runs().getFirst().levels().get(STRUCTURE).stale());
    }

    @Test
    void levelsLeftOutMeansAllAndAnEmptyListIsRefused() {
        assertThrows(BaselineException.NoLevels.class, () -> service.delete(PROJECT, Set.of()));
        assertThrows(BaselineException.NoLevels.class, () -> service.start(PROJECT, Set.of()));

        service.delete(PROJECT, null);
        assertEquals(Set.of(SIMPLE, STRUCTURE), store.deleted);
        assertFalse(lock.held);
    }

    // ---------------------------------------------------------------- parts

    private static final class Store extends BaselineRepository {

        final List<BaselineRun> runs = new ArrayList<>();
        final Map<String, BaselineBuild> builds = new HashMap<>();
        final Map<UUID, Set<String>> hashes = new HashMap<>();
        Set<BaselineLevel> deleted = Set.of();
        int replaced;

        Store() {
            super(null, null);
        }

        @Override
        public List<BaselineRun> activeRuns(UUID projectId) {
            return List.copyOf(runs);
        }

        @Override
        public List<BaselineBuild> builds(UUID projectId) {
            return List.copyOf(builds.values());
        }

        @Override
        public Set<String> embeddedHashes(UUID documentId, short spaceId) {
            return hashes.getOrDefault(documentId, Set.of());
        }

        @Override
        public BaselineBuild replace(NewBuild b) {
            replaced++;
            hashes.computeIfAbsent(b.run().documentId(), k -> new HashSet<>()).addAll(b.vectors().keySet());
            BaselineBuild build = new BaselineBuild(b.run().runId(), b.level(), b.spaceId(), b.recipe(),
                    b.drafts().size(), b.vectors().size(), b.drafts().size() - b.vectors().size(), b.inputTokens(),
                    Instant.now());
            builds.put(b.run().runId() + "/" + b.level(), build);
            return build;
        }

        @Override
        public void delete(UUID projectId, Set<BaselineLevel> levels) {
            deleted = Set.copyOf(levels);
        }
    }

    private static final class Indexer extends BaselineIndexer {

        final Map<BaselineLevel, List<String>> texts = new HashMap<>(Map.of(SIMPLE, List.of("s"), STRUCTURE, List.of("t")));
        final Set<UUID> unreadable = new HashSet<>();
        SimpleChunker.Settings simple = new SimpleChunker.Settings(400, 60);

        Indexer() {
            super(null, null, null, null, null, null, null);
        }

        @Override
        public Source read(BaselineRun run) {
            if (unreadable.contains(run.runId())) {
                throw new IllegalStateException("No content list");
            }
            return new Source(run, null, null);
        }

        @Override
        public Index index(Source source, BaselineLevel level, EmbeddingSpace space) {
            List<BaselineDraft> drafts = new ArrayList<>();
            texts.get(level).forEach(t -> drafts.add(draft(drafts.size() + 1, t)));
            return new Index(level == SIMPLE ? simpleRecipe(space) : BaselineRecipe.structure(source.run().profile()), drafts);
        }

        @Override
        public BaselineRecipe simpleRecipe(EmbeddingSpace space) {
            return BaselineRecipe.simple(simple);
        }
    }

    private static final class Lock extends BaselineLock {

        boolean held;

        Lock() {
            super(null, null);
        }

        @Override
        public Optional<Held> tryAcquire(UUID projectId) {
            if (held) {
                return Optional.empty();
            }
            held = true;
            return Optional.of(() -> held = false);
        }

        @Override
        public boolean isHeld(UUID projectId) {
            return held;
        }
    }

    private static final class Spaces extends EmbeddingSpaceService {

        EmbeddingSpace active = space(1);
        boolean served = true;
        int checks;

        Spaces() {
            super(null, null, null, null, null, null, null);
        }

        @Override
        public Optional<EmbeddingSpace> activeSpace() {
            return Optional.ofNullable(active);
        }

        @Override
        public CheckRow requirePassingCheck(short spaceId, CheckContext context) {
            checks++;
            if (!served) {
                throw new EmbeddingSpaceException.InvalidState("not the model");
            }
            return null;
        }
    }

    private static final class Embeddings extends EmbeddingService {

        final List<String> inputs = new ArrayList<>();
        final List<Integer> batches = new ArrayList<>();
        int failAfter = Integer.MAX_VALUE;

        Embeddings() {
            super(null, null);
        }

        @Override
        public List<float[]> embedInputs(List<String> texts) {
            if (batches.size() >= failAfter) {
                throw new LlmException.Unavailable("connection refused", null);
            }
            batches.add(texts.size());
            inputs.addAll(texts);
            return texts.stream().map(t -> new float[]{1, 0, 0}).toList();
        }
    }

    /** Runs a build before {@code start} returns. */
    private static ExecutorService inline() {
        return new AbstractExecutorService() {
            @Override
            public void execute(Runnable command) {
                command.run();
            }

            @Override
            public void shutdown() {
            }

            @Override
            public List<Runnable> shutdownNow() {
                return List.of();
            }

            @Override
            public boolean isShutdown() {
                return false;
            }

            @Override
            public boolean isTerminated() {
                return false;
            }

            @Override
            public boolean awaitTermination(long timeout, TimeUnit unit) {
                return true;
            }
        };
    }
}
