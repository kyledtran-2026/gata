package net.peaxy.gata.intake.ingestion.worker;

import jakarta.annotation.PreDestroy;
import net.peaxy.gata.core.util.Durations;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.step.StepHandler;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * Moves ingestion runs through their steps (Phase 1 design, section 6). Replaces PipelineService.
 *
 * <p>Each instance polls gata_ingestion_runs, claims runs with FOR UPDATE SKIP LOCKED, and runs
 * each step on a virtual thread within that step's concurrency limit. While a step runs, a
 * heartbeat extends its lease; if the instance stops, the lease expires and another instance
 * resumes the run. All state is in the database, so nothing is lost on a crash.
 *
 * <p>Every attempt is closed with an {@link AttemptOutcome}, so metrics can tell a failure that
 * was retried from one that stopped the run, and both from a worker that went away.
 *
 * <p><b>Lanes.</b> Each poll first lets waiting runs into every {@link Lane} that has a free slot
 * ({@link RunRepository#admit}), then claims the rest. A run waiting for a lane stays in the table
 * as it is; the next poll after a run leaves the lane lets the next one in, so no message is
 * needed. Steps outside the lanes go on meanwhile: MinerU parses the next document while the model
 * steps work on this one.
 *
 * <p><b>Service pauses.</b> A step that finds its service down ({@link StepResult.Paused}) pauses
 * the service ({@link ServiceMonitor}) and gives its run back without counting the attempt. Until a
 * probe finds the service back, no poll claims or admits a step that needs it; the other steps go
 * on. Each poll probes the paused services that are due before it claims.
 */
@Component
@EnableConfigurationProperties(WorkerProperties.class)
public class IngestionWorker {

    private static final Logger LOG = LoggerFactory.getLogger(IngestionWorker.class);

    private final WorkerProperties props;
    private final RunRepository runs;
    private final Lanes lanes;
    private final ServiceMonitor monitor;
    private final JsonMapper json;
    private final Map<Step, StepHandler> handlers;
    private final StepExecutor executor;
    private final String workerId;
    private volatile boolean running;
    private Thread poller;

    public IngestionWorker(WorkerProperties props, RunRepository runs, Lanes lanes, ServiceMonitor monitor,
                           JsonMapper json, List<StepHandler> handlerBeans) {
        this.props = props;
        this.runs = runs;
        this.lanes = lanes;
        this.monitor = monitor;
        this.json = json;
        Map<Step, StepHandler> byStep = new EnumMap<>(Step.class);
        for (StepHandler handler : handlerBeans) {
            StepHandler other = byStep.putIfAbsent(handler.step(), handler);
            if (other != null) {
                throw new IllegalStateException("Two handlers for step " + handler.step() + ": " + other + ", "
                        + handler);
            }
        }
        this.handlers = Collections.unmodifiableMap(byStep);
        this.executor = new StepExecutor(props.stepConcurrency(), props.defaultConcurrency(), props.shutdownTimeout());
        this.workerId = props.workerId() + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * Starts polling once the application is ready, which is after every ApplicationRunner
     * (including EnvironmentInitializer) has finished. Fails startup if a mapped step has no handler,
     * or a lane names a step no step list uses (a typo would leave the lane empty forever).
     */
    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        Set<Step> mapped = runs.mappedSteps();
        Set<Step> missing = mapped.stream()
                .filter(step -> step != Step.first() && !handlers.containsKey(step))  // the upload itself is step 100
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(Step.class)));
        if (!missing.isEmpty()) {
            throw new IllegalStateException("No StepHandler for steps " + missing + " used in gata_map_ingestion_steps");
        }
        Set<Step> unknownLaneSteps = lanes.unknownSteps(mapped);
        if (!unknownLaneSteps.isEmpty()) {
            throw new IllegalStateException("gata.worker.lanes names steps " + unknownLaneSteps
                    + " that no step list in gata_map_ingestion_steps uses");
        }
        if (!props.enabled()) {
            LOG.info("Ingestion worker disabled (gata.worker.enabled=false)");
            return;
        }
        // Only a polling instance touches lane slots: an API-only instance may run other settings.
        int cleared = runs.clearUnknownLanes(lanes.names());
        if (cleared > 0) {
            LOG.info("Gave up the slots of {} runs in lanes no longer configured", cleared);
        }
        for (Lane lane : lanes.all()) {
            LOG.info("Lane {}: steps {}, {} run(s) at once, {} in it now", lane.name(), lane.steps(),
                    lane.capacity(), runs.occupancy(lane));
        }
        running = true;
        poller = Thread.ofVirtual().name("gata-poller").start(this::pollLoop);
        LOG.info("Ingestion worker {} started; handlers for steps {}", workerId, handlers.keySet());
    }

    @PreDestroy
    public void stop() {
        running = false;
        if (poller != null) {
            poller.interrupt();
        }
        // Interrupts running steps; their leases expire and another instance resumes them.
        executor.close();
    }

    /** One polling cycle. Public so tests can drive the worker without the background thread. */
    public int pollOnce() {
        monitor.probeDue();
        // Steps without a free executor slot, and steps of paused services.
        Set<Step> blocked = handlers.keySet().stream()
                .filter(step -> executor.available(step) == 0)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(Step.class)));
        blocked.addAll(monitor.blockedSteps());
        List<ClaimedRun> claimed = new ArrayList<>();
        for (Lane lane : lanes.all()) {
            List<ClaimedRun> admitted = runs.admit(lane, props.batchSize(), workerId, props.leaseDuration(), blocked);
            admitted.forEach(run -> LOG.info("Run {} entered lane {} at step {}", run.runId(), lane.name(), run.step()));
            claimed.addAll(admitted);
        }
        claimed.addAll(runs.claim(props.batchSize(), workerId, props.leaseDuration(), blocked));
        for (ClaimedRun run : claimed) {
            if (run.attempt() > props.maxAttempts()) {
                // A run whose worker kept dying mid-step (each expired lease counts as an attempt).
                runs.failExhausted(run, workerId, "Step " + run.step() + " did not finish after "
                        + props.maxAttempts() + " attempts" + over(run));
                continue;
            }
            if (!executor.trySubmit(run.step(), () -> execute(run))) {
                runs.release(run.runId(), workerId);
            }
        }
        return claimed.size();
    }

    // ---------------------------------------------------------------- polling

    private void pollLoop() {
        while (running) {
            try {
                pollOnce();
            } catch (RuntimeException e) {
                LOG.error("Polling failed; retrying after {}", props.pollInterval(), e);
            }
            try {
                Thread.sleep(props.pollInterval());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    // ---------------------------------------------------------------- one step

    private void execute(ClaimedRun claimed) {
        AtomicBoolean leaseHeld = new AtomicBoolean(true);
        Thread heartbeat = Thread.ofVirtual().name("gata-lease-" + claimed.runId())
                .start(() -> heartbeatLoop(claimed.runId(), leaseHeld));
        UUID logId = null;
        try {
            runs.failStaleAttempts(claimed.runId());
            logId = runs.startAttempt(claimed.runId(), claimed.step(), claimed.attempt(), workerId);
            RunContext ctx = runs.loadContext(claimed.runId(), workerId, leaseHeld::get).orElseThrow();
            StepHandler handler = handlers.get(claimed.step());

            StepResult result;
            long start = System.nanoTime();
            try {
                result = handler.execute(ctx);
            } catch (CancellationException e) {
                // Handled below with the other cancellations, so a shutdown inside the handler also
                // gives the run back instead of leaving it to its lease. Caught here only so the
                // catch-all next does not turn it into a retry.
                throw e;
            } catch (Exception e) {
                LOG.error("Run {} step {} threw; will retry", claimed.runId(), claimed.step(), e);
                result = StepResult.retry(e.toString());
            }
            LOG.info("Run {} step {} attempt {}: {} in {}", claimed.runId(), claimed.step(), claimed.attempt(),
                    result.getClass().getSimpleName(), Durations.human(Durations.since(start)));
            apply(claimed, logId, result);
        } catch (CancellationException e) {
            // Clear the interrupt flag first: the JDBC driver or pool may refuse work on an interrupted thread.
            Thread.interrupted();
            if (leaseHeld.get()) {
                // Shutdown, not a failure. Give the run back now, so the next start claims it right away
                // and this attempt doesn't count toward max-attempts.
                LOG.warn("Run {} step {} stopped: interrupted (shutdown)", claimed.runId(), claimed.step());
                runs.finishAttempt(logId, AttemptOutcome.INTERRUPTED, "interrupted (shutdown)", "{}");
                runs.release(claimed.runId(), workerId);
            } else {
                LOG.warn("Run {} step {} stopped: lease lost to another worker", claimed.runId(), claimed.step());
                runs.finishAttempt(logId, AttemptOutcome.LEASE_LOST, "lease lost to another worker", "{}");
            }
        } catch (RuntimeException e) {
            // Database or bookkeeping failure: leave the run RUNNING; its lease expires and it is retried.
            LOG.error("Run {} step {}: worker bookkeeping failed", claimed.runId(), claimed.step(), e);
        } finally {
            heartbeat.interrupt();
        }
    }

    /**
     * Decides what the result means ({@link StepDecision}: optional steps skip instead of failing,
     * failed items make the step PARTIAL, a service found down pauses it) and records it in one
     * transaction. The service is paused before the run is given back, so no poll in between claims
     * the run again.
     */
    private void apply(ClaimedRun claimed, UUID logId, StepResult result) {
        int pauses = result instanceof StepResult.Paused ? runs.pauses(claimed.runId(), claimed.step()) : 0;
        StepDecision decision = StepDecision.of(result, claimed.optional(), claimed.attempt(), props.maxAttempts(),
                pauses, props.services().maxPausesPerStep(), () -> over(claimed));
        String details = result instanceof StepResult.Done done ? json.writeValueAsString(done.details()) : "{}";
        Duration delay = decision.run() == StepDecision.RunAction.PAUSE && result instanceof StepResult.Paused paused
                ? monitor.pause(paused.service(), paused.reason())
                : props.retryBackoff().multipliedBy(claimed.attempt());
        boolean owned = runs.close(claimed, workerId, logId, decision, details, delay);
        if (owned && decision.attempt() == AttemptOutcome.PAUSED) {
            LOG.info("Run {} step {} waits {} for {}", claimed.runId(), claimed.step(), Durations.human(delay),
                    ((StepResult.Paused) result).service());
        }
        if (owned && decision.attempt() == AttemptOutcome.SKIPPED) {
            LOG.warn("Run {} step {} skipped (optional): {}", claimed.runId(), claimed.step(), decision.attemptError());
        }
        if (!owned) {
            LOG.warn("Run {} step {}: result not saved because another worker owns the run now",
                    claimed.runId(), claimed.step());
        }
    }

    /**
     * " over 12 min 41 s": the time from the start of the step's first attempt to now, backoff
     * waits included, so the error says how long the run was kept trying. Empty when the log has
     * no first attempt, so a missing row never blocks marking the run FAILED.
     */
    private String over(ClaimedRun claimed) {
        return runs.timeSinceFirstAttempt(claimed.runId(), claimed.step())
                .map(d -> " over " + Durations.human(d))
                .orElse("");
    }

    private void heartbeatLoop(UUID runId, AtomicBoolean leaseHeld) {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(props.heartbeatInterval());
            } catch (InterruptedException e) {
                return;
            }
            try {
                if (!runs.heartbeat(runId, workerId, props.leaseDuration())) {
                    leaseHeld.set(false);
                    LOG.warn("Run {}: lease lost", runId);
                    return;
                }
            } catch (RuntimeException e) {
                // Keep trying; the lease is only lost if it actually expires.
                LOG.warn("Run {}: heartbeat failed: {}", runId, e.getMessage());
            }
        }
    }
}
