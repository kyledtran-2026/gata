package net.peaxy.gata.intake.source;

import jakarta.annotation.PreDestroy;
import net.peaxy.gata.intake.ingestion.IngestionService;
import net.peaxy.gata.intake.ingestion.model.IngestRequest;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.model.RetireReason;
import net.peaxy.gata.intake.ingestion.model.UploadResult;
import net.peaxy.gata.intake.ingestion.worker.WorkerProperties;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Runs syncs (source design, section 7): list the source completely, ingest each item through the
 * shared ingest path, then retire what the listing no longer has, within the retirement limit.
 *
 * <p>A sync holds its source with a lease renewed by a heartbeat, like a worker holds a run. If the
 * instance stops, the lease expires, the next claim closes the abandoned sync row as FAILED, and a
 * new sync starts from the beginning: every step is safe to repeat, because unchanged items are
 * settled by their version token and changed ones by their content hash.
 */
@Service
public class SyncService {

    private static final Logger LOG = LoggerFactory.getLogger(SyncService.class);

    private final SourceRepository repository;
    private final SourceService sources;
    private final SourceConnectors connectors;
    private final IngestionService ingestion;
    private final SourceProperties props;
    private final String workerId;
    private final AtomicInteger running = new AtomicInteger();
    private final ExecutorService syncThreads = Executors.newVirtualThreadPerTaskExecutor();

    public SyncService(SourceRepository repository, SourceService sources, SourceConnectors connectors,
                       IngestionService ingestion, SourceProperties props, WorkerProperties workerProps) {
        this.repository = repository;
        this.sources = sources;
        this.connectors = connectors;
        this.ingestion = ingestion;
        this.props = props;
        this.workerId = workerProps.workerId() + "-src-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** Stops running syncs; their leases expire and the next claim of each source starts it again. */
    @PreDestroy
    public void stop() {
        syncThreads.shutdownNow();
    }

    public String workerId() {
        return workerId;
    }

    /** Syncs running on this instance. */
    public int running() {
        return running.get();
    }

    /**
     * Starts a sync of the source now, on this instance.
     *
     * @throws SourceException.SyncInProgress when a live sync holds the source
     */
    public UUID startNow(UUID sourceId, boolean allowRetireAll) {
        SourceRow source = sources.require(sourceId);
        if (!source.type().pulled()) {
            throw new SourceException.InvalidState("The upload source is not synced; files reach it by upload");
        }
        if (!repository.claim(sourceId, workerId, props.leaseDuration())) {
            throw new SourceException.SyncInProgress(sourceId);
        }
        return startClaimed(sourceId, SyncTrigger.API, allowRetireAll);
    }

    /** Starts a sync of a source this instance has just claimed. Returns the sync id. */
    public UUID startClaimed(UUID sourceId, SyncTrigger trigger, boolean allowRetireAll) {
        UUID syncId;
        try {
            repository.failStaleSyncs(sourceId);
            syncId = repository.insertSync(sourceId, trigger, allowRetireAll, workerId);
        } catch (RuntimeException e) {
            repository.release(sourceId, workerId);
            throw e;
        }
        running.incrementAndGet();
        syncThreads.submit(() -> {
            try {
                execute(sourceId, syncId, allowRetireAll);
            } finally {
                running.decrementAndGet();
            }
        });
        return syncId;
    }

    // ---------------------------------------------------------------- one sync

    private record Outcome(SyncStatus status, SyncCounts counts, @Nullable String error, List<SyncFailure> failures) {
    }

    /** Runs the sync and records its outcome; never throws, so the lease is always released. */
    void execute(UUID sourceId, UUID syncId, boolean allowRetireAll) {
        AtomicBoolean leaseHeld = new AtomicBoolean(true);
        Thread heartbeat = Thread.ofVirtual().name("gata-source-lease-" + sourceId)
                .start(() -> heartbeatLoop(sourceId, leaseHeld));
        Tally tally = new Tally(props.maxRecordedFailures());
        Outcome outcome;
        long start = System.nanoTime();
        try {
            outcome = sync(sourceId, allowRetireAll, leaseHeld, tally);
        } catch (SourceException e) {
            outcome = new Outcome(SyncStatus.FAILED, tally.counts(0, 0), e.getMessage(), tally.failures());
        } catch (RuntimeException e) {
            LOG.error("Sync {} of source {} failed", syncId, sourceId, e);
            outcome = new Outcome(SyncStatus.FAILED, tally.counts(0, 0), e.toString(), tally.failures());
        } finally {
            heartbeat.interrupt();
        }
        // Clear an interrupt from shutdown first: the JDBC driver may refuse work on an interrupted thread.
        boolean interrupted = Thread.interrupted();
        try {
            repository.finishSync(syncId, outcome.status(), outcome.counts(), outcome.error(), outcome.failures());
            repository.release(sourceId, workerId);
        } catch (RuntimeException e) {
            // The lease expires and the next claim closes this sync row as FAILED.
            LOG.error("Sync {} of source {}: could not record the outcome", syncId, sourceId, e);
        }
        LOG.info("Sync {} of source {}: {} in {} ms, {}{}", syncId, sourceId, outcome.status(),
                (System.nanoTime() - start) / 1_000_000, outcome.counts(),
                outcome.error() == null ? "" : " (" + outcome.error() + ")");
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private Outcome sync(UUID sourceId, boolean allowRetireAll, AtomicBoolean leaseHeld, Tally tally) {
        SourceRow source = sources.require(sourceId);
        SourceConnector connector = connectors.require(source.type());
        SourceConfig config = sources.config(source);
        connector.validate(config);
        ProjectRef project = config.project();

        Map<String, SourceRef> listing = list(connector, config, tally);
        Set<String> processable = ingestion.processableExtensions();
        Map<String, SourceDocument> existing = repository.documents(sourceId).stream()
                .collect(Collectors.toMap(SourceDocument::externalId, Function.identity()));

        for (List<SourceRef> wave : SyncPlan.waves(listing.values())) {
            ingestWave(wave, source, project, connector, config, processable, existing, leaseHeld, tally);
        }
        if (!leaseHeld.get()) {
            // Another instance may be syncing this source now; retiring from a stale view could undo its work.
            throw new SourceException.InvalidState("Lease lost during the sync; nothing was retired");
        }

        SyncPlan plan = SyncPlan.retirements(existing.values(), listing.keySet(), allowRetireAll,
                props.maxRetireShare(), props.retireAlwaysAllowed());
        int retired = repository.retireWithDescendants(plan.retire(), RetireReason.MISSING);
        SyncStatus status = plan.blockedReason() == null ? SyncStatus.DONE : SyncStatus.BLOCKED;
        return new Outcome(status, tally.counts(retired, plan.blocked()), plan.blockedReason(), tally.failures());
    }

    /** The complete listing by external id. Duplicates keep the first and count as failed. */
    private Map<String, SourceRef> list(SourceConnector connector, SourceConfig config, Tally tally) {
        Map<String, SourceRef> listing = new LinkedHashMap<>();
        try (Stream<SourceRef> refs = connector.list(config)) {
            refs.forEach(ref -> {
                if (listing.putIfAbsent(ref.externalId(), ref) != null) {
                    tally.fail(ref, "Listed twice by the source; the first entry was used");
                }
            });
        } catch (SourceException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new SourceException.ListingFailed("Listing the source failed: " + e.getMessage(), e);
        }
        tally.listed.set(listing.size());
        return listing;
    }

    /** Ingests one wave, at most fetch-concurrency items at once, and waits for all of them. */
    private void ingestWave(List<SourceRef> wave, SourceRow source, ProjectRef project, SourceConnector connector,
                            SourceConfig config, Set<String> processable, Map<String, SourceDocument> existing,
                            AtomicBoolean leaseHeld, Tally tally) {
        Semaphore slots = new Semaphore(props.fetchConcurrency());
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (SourceRef ref : wave) {
                pool.submit(() -> {
                    if (!leaseHeld.get()) {
                        return;
                    }
                    slots.acquireUninterruptibly();
                    try {
                        ingestItem(ref, source, project, connector, config, processable, existing.get(ref.externalId()), tally);
                    } finally {
                        slots.release();
                    }
                });
            }
        }
    }

    private void ingestItem(SourceRef ref, SourceRow source, ProjectRef project, SourceConnector connector,
                            SourceConfig config, Set<String> processable, @Nullable SourceDocument document, Tally tally) {
        if (!processable.contains(ref.ext())) {
            tally.unsupported.incrementAndGet();
            return;
        }
        if (document != null && document.retiredByHand()) {
            tally.skipped.incrementAndGet();
            return;
        }
        IngestRequest request = new IngestRequest(source.id(), ref.externalId(), ref.title(), ref.ext(),
                ref.versionToken(), ref.link() == null ? null : ref.link().toString(), ref.path(),
                ref.parentExternalId(), ref.modified(), () -> connector.fetch(config, ref), false, false);
        UploadResult result;
        try {
            result = ingestion.ingest(project, request);
        } catch (RuntimeException e) {
            tally.fail(ref, reason(e));
            return;
        }
        if (result.restored()) {
            tally.restored.incrementAndGet();
        }
        AtomicInteger counter = switch (result.action()) {
            case CREATED -> tally.newDocuments;
            case NEW_VERSION -> tally.newVersions;
            case UNCHANGED -> tally.unchanged;
            case SKIPPED -> tally.skipped;
            // The token changed but the content did not: no new version.
            case EXISTING, IN_PROGRESS, RETRIGGERED, NEW_RUN -> tally.tokenOnly;
        };
        counter.incrementAndGet();
    }

    private static String reason(RuntimeException e) {
        return switch (e) {
            case ResponseStatusException r -> r.getReason() == null ? r.getMessage() : r.getReason();
            case SourceException s -> s.getMessage();
            default -> e.toString();
        };
    }

    private void heartbeatLoop(UUID sourceId, AtomicBoolean leaseHeld) {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(props.heartbeatInterval());
            } catch (InterruptedException e) {
                return;
            }
            try {
                if (!repository.heartbeat(sourceId, workerId, props.leaseDuration())) {
                    leaseHeld.set(false);
                    LOG.warn("Source {}: sync lease lost", sourceId);
                    return;
                }
            } catch (RuntimeException e) {
                // Keep trying; the lease is only lost if it actually expires.
                LOG.warn("Source {}: heartbeat failed: {}", sourceId, e.getMessage());
            }
        }
    }

    /** Counts of one sync, updated from the item threads. */
    private static final class Tally {
        final AtomicInteger listed = new AtomicInteger();
        final AtomicInteger newDocuments = new AtomicInteger();
        final AtomicInteger newVersions = new AtomicInteger();
        final AtomicInteger unchanged = new AtomicInteger();
        final AtomicInteger tokenOnly = new AtomicInteger();
        final AtomicInteger restored = new AtomicInteger();
        final AtomicInteger skipped = new AtomicInteger();
        final AtomicInteger unsupported = new AtomicInteger();
        final AtomicInteger failed = new AtomicInteger();
        private final List<SyncFailure> failures = Collections.synchronizedList(new ArrayList<>());
        private final int maxRecorded;

        Tally(int maxRecorded) {
            this.maxRecorded = maxRecorded;
        }

        void fail(SourceRef ref, String reason) {
            if (failed.incrementAndGet() <= maxRecorded) {
                failures.add(new SyncFailure(ref.externalId(), ref.title(), reason));
            }
        }

        List<SyncFailure> failures() {
            synchronized (failures) {
                return List.copyOf(failures);
            }
        }

        SyncCounts counts(int retired, int retireBlocked) {
            return new SyncCounts(listed.get(), newDocuments.get(), newVersions.get(), unchanged.get(), tokenOnly.get(),
                    restored.get(), retired, retireBlocked, skipped.get(), unsupported.get(), failed.get());
        }
    }
}
