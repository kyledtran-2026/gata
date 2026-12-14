package net.peaxy.gata.intake.source;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Starts syncs of sources whose interval has come round. Each instance polls gata_sources and
 * claims due sources with FOR UPDATE SKIP LOCKED, so several instances share the work and never
 * sync one source twice at once. All state is in the database, so a restart loses nothing.
 */
@Component
public class SourceScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(SourceScheduler.class);

    private final SourceRepository repository;
    private final SyncService syncs;
    private final SourceProperties props;
    private volatile boolean running;
    private Thread poller;

    public SourceScheduler(SourceRepository repository, SyncService syncs, SourceProperties props) {
        this.repository = repository;
        this.syncs = syncs;
        this.props = props;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!props.schedulerEnabled()) {
            LOG.info("Source scheduler disabled (gata.sources.scheduler-enabled=false); syncs start only through the API");
            return;
        }
        running = true;
        poller = Thread.ofVirtual().name("gata-source-scheduler").start(this::pollLoop);
        LOG.info("Source scheduler {} started; polling every {}", syncs.workerId(), props.pollInterval());
    }

    @PreDestroy
    public void stop() {
        running = false;
        if (poller != null) {
            poller.interrupt();
        }
    }

    /** One polling cycle: claims as many due sources as this instance has free sync slots. Public for tests. */
    public int pollOnce() {
        int free = props.maxConcurrentSyncs() - syncs.running();
        if (free <= 0) {
            return 0;
        }
        List<UUID> claimed = repository.claimDue(free, syncs.workerId(), props.leaseDuration());
        for (UUID sourceId : claimed) {
            try {
                syncs.startClaimed(sourceId, SyncTrigger.SCHEDULE, false);
            } catch (RuntimeException e) {
                LOG.error("Could not start the scheduled sync of source {}", sourceId, e);
            }
        }
        return claimed.size();
    }

    private void pollLoop() {
        while (running) {
            try {
                pollOnce();
            } catch (RuntimeException e) {
                LOG.error("Source polling failed; retrying after {}", props.pollInterval(), e);
            }
            try {
                Thread.sleep(props.pollInterval());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
