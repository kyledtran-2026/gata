package net.peaxy.gata.intake.learning;

import jakarta.annotation.PreDestroy;
import net.peaxy.gata.intake.ingestion.worker.WorkerProperties;
import net.peaxy.gata.intake.learning.LearningAnalyzer.LeaseLost;
import net.peaxy.gata.intake.learning.LearningAnalyzer.Result;
import net.peaxy.gata.intake.learning.LearningSessionRepository.Claim;
import net.peaxy.gata.intake.learning.LearningSessionRepository.NewProposal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.UUID;

/**
 * Runs learning analyses in the background. Each instance polls for sessions in ANALYZING and
 * claims one at a time with a lease, like the worker claims runs: two instances never analyze the
 * same session, and a session whose instance stopped is claimed again once its lease expires and
 * analyzed from the start. All state is in the database, so a restart loses nothing.
 *
 * <p>An analysis is CPU-bound and runs on the polling thread, one at a time per instance: it shares
 * the machine with the worker's parsing and model steps, and a second analysis at once would only
 * slow both.
 *
 * <p>The results are written in one transaction, and only while the session is still this
 * instance's and still the same analysis: a session cancelled, taken over, or analyzed again
 * meanwhile keeps what its new owner writes.
 */
@Component
public class LearningJobRunner {

    private static final Logger LOG = LoggerFactory.getLogger(LearningJobRunner.class);
    /** Longest error kept on the session; the full stack trace is in the log. */
    static final int MAX_ERROR_CHARS = 2_000;

    private final LearningSessionRepository sessions;
    private final LearningAnalyzer analyzer;
    private final LearningProperties props;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final String workerId;
    private volatile boolean running;
    private Thread poller;

    public LearningJobRunner(LearningSessionRepository sessions, LearningAnalyzer analyzer, LearningProperties props,
                             PlatformTransactionManager transactionManager, JsonMapper json, WorkerProperties worker) {
        this.sessions = sessions;
        this.analyzer = analyzer;
        this.props = props;
        this.tx = new TransactionTemplate(transactionManager);
        this.json = json;
        // A suffix of its own, so two instances on one host never renew each other's leases.
        this.workerId = worker.workerId() + "-learning-" + UUID.randomUUID().toString().substring(0, 8);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!props.jobEnabled()) {
            LOG.info("Learning analyses do not run on this instance (gata.learning.job-enabled=false)");
            return;
        }
        running = true;
        poller = Thread.ofVirtual().name("gata-learning-job").start(this::pollLoop);
        LOG.info("Learning job {} started; polling every {}", workerId, props.pollInterval());
    }

    @PreDestroy
    public void stop() {
        running = false;
        if (poller != null) {
            poller.interrupt();
        }
    }

    /** Claims and analyzes one session; false when none was waiting. Public for tests. */
    public boolean pollOnce() {
        Claim claim = sessions.claim(workerId, props.leaseDuration()).orElse(null);
        if (claim == null) {
            return false;
        }
        run(claim);
        return true;
    }

    String workerId() {
        return workerId;
    }

    void run(Claim claim) {
        LOG.info("Learning session {}: analysis {} started ({})", claim.sessionId(), claim.analysisNo(), claim.method());
        try {
            Result result = analyzer.analyze(claim, heartbeat(claim.sessionId()));
            Boolean stored = tx.execute(status -> store(claim, result));
            if (Boolean.TRUE.equals(stored)) {
                LOG.info("Learning session {}: analysis {} done; {} samples in {} groups, {} excluded, {} ms",
                        claim.sessionId(), claim.analysisNo(), result.report().samplesUsed(),
                        result.report().groups().size(), result.excluded().size(), result.report().durationMs());
            } else {
                LOG.info("Learning session {}: analysis {} finished after the session changed; its results are dropped",
                        claim.sessionId(), claim.analysisNo());
            }
        } catch (LeaseLost e) {
            LOG.info("{}; analysis {} stopped", e.getMessage(), claim.analysisNo());
        } catch (RuntimeException e) {
            LOG.error("Learning session {}: analysis {} failed", claim.sessionId(), claim.analysisNo(), e);
            String error = e.getClass().getSimpleName() + ": " + e.getMessage();
            sessions.fail(claim.sessionId(), workerId,
                    error.length() > MAX_ERROR_CHARS ? error.substring(0, MAX_ERROR_CHARS) : error);
        }
    }

    /** Writes the analysis's results; false when the session is no longer this instance's analysis. */
    boolean store(Claim claim, Result result) {
        if (!sessions.lockOwned(claim.sessionId(), workerId, claim.analysisNo())) {
            return false;
        }
        sessions.clearAnalysis(claim.sessionId());
        result.placed().forEach((documentId, placed) ->
                sessions.place(claim.sessionId(), documentId, placed.groupNo(), placed.role()));
        result.excluded().forEach((documentId, reason) ->
                sessions.excludeByAnalysis(claim.sessionId(), documentId, reason));
        sessions.supersede(claim.sessionId(), claim.analysisNo());
        for (NewProposal proposal : result.proposals()) {
            sessions.insertProposal(claim.sessionId(), claim.analysisNo(), proposal);
        }
        return sessions.finish(claim.sessionId(), workerId, json.writeValueAsString(result.report()));
    }

    /** Renews the lease at most once per heartbeat interval; throws LeaseLost when it cannot. */
    private LearningAnalyzer.Heartbeat heartbeat(UUID sessionId) {
        Duration interval = props.heartbeatInterval();
        long[] last = {System.nanoTime()};
        return () -> {
            if (Thread.currentThread().isInterrupted()) {
                throw new LeaseLost(sessionId); // shutting down: another instance resumes it
            }
            long now = System.nanoTime();
            if (now - last[0] < interval.toNanos()) {
                return;
            }
            if (!sessions.heartbeat(sessionId, workerId, props.leaseDuration())) {
                throw new LeaseLost(sessionId);
            }
            last[0] = now;
        };
    }

    private void pollLoop() {
        while (running) {
            try {
                while (running && pollOnce()) {
                    // Sessions waiting one behind another are analyzed without pausing.
                }
            } catch (RuntimeException e) {
                LOG.error("Learning job polling failed; retrying after {}", props.pollInterval(), e);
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
