package net.peaxy.gata.intake.ingestion.worker;

import jakarta.annotation.PreDestroy;
import net.peaxy.gata.core.util.Durations;
import net.peaxy.gata.intake.ingestion.step.RunContext;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.peaxy.gata.intake.ingestion.step.Steps;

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
 */
@Component
@EnableConfigurationProperties(WorkerProperties.class)
public class IngestionWorker {

    private static final Logger LOG = LoggerFactory.getLogger(IngestionWorker.class);

    private final WorkerProperties props;
    private final RunRepository runs;
    private final JsonMapper json;
    private final Map<Integer, StepHandler> handlers;
    private final StepExecutor executor;
    private final String workerId;
    private volatile boolean running;
    private Thread poller;

    public IngestionWorker(WorkerProperties props, RunRepository runs, JsonMapper json, List<StepHandler> handlerBeans) {
        this.props = props;
        this.runs = runs;
        this.json = json;
        this.handlers = handlerBeans.stream().collect(Collectors.toMap(StepHandler::stepId, Function.identity(),
                (a, b) -> {
                    throw new IllegalStateException("Two handlers for step " + a.stepId() + ": " + a + ", " + b);
                }));
        this.executor = new StepExecutor(props.stepConcurrency(), props.defaultConcurrency(), props.shutdownTimeout());
        this.workerId = props.workerId() + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * Starts polling once the application is ready, which is after every ApplicationRunner
     * (including EnvironmentInitializer) has finished. Fails startup if a mapped step has no handler.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        Set<Integer> missing = runs.mappedStepIds().stream()
                .filter(step -> step != Steps.UPLOAD && !handlers.containsKey(step))  // the upload itself does step 100
                .collect(Collectors.toSet());
        if (!missing.isEmpty()) {
            throw new IllegalStateException("No StepHandler for steps " + missing + " used in gata_map_ingestion_steps");
        }
        if (!props.enabled()) {
            LOG.info("Ingestion worker disabled (gata.worker.enabled=false)");
            return;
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
        Set<Integer> fullSteps = handlers.keySet().stream()
                .filter(step -> executor.available(step) == 0)
                .collect(Collectors.toSet());
        List<ClaimedRun> claimed = runs.claim(props.batchSize(), workerId, props.leaseDuration(), fullSteps);
        for (ClaimedRun run : claimed) {
            if (run.attempt() > props.maxAttempts()) {
                // A run whose worker kept dying mid-step (each expired lease counts as an attempt).
                runs.markFailed(run.runId(), workerId, "Step " + run.step() + " did not finish after "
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

    private void apply(ClaimedRun claimed, UUID logId, StepResult result) {
        boolean owned = switch (result) {
            case StepResult.Done done -> {
                runs.finishAttempt(logId, AttemptOutcome.DONE, null, json.writeValueAsString(done.details()));
                yield runs.markDone(claimed.runId(), workerId);
            }
            case StepResult.Retry retry -> {
                if (claimed.attempt() >= props.maxAttempts()) {
                    runs.finishAttempt(logId, AttemptOutcome.GAVE_UP, retry.reason(), "{}");
                    yield runs.markFailed(claimed.runId(), workerId, "Gave up after " + claimed.attempt()
                            + " attempts" + over(claimed) + ": " + retry.reason());
                }
                runs.finishAttempt(logId, AttemptOutcome.RETRY, retry.reason(), "{}");
                Duration delay = props.retryBackoff().multipliedBy(claimed.attempt());
                yield runs.markRetry(claimed.runId(), workerId, retry.reason(), delay);
            }
            case StepResult.Fail fail -> {
                runs.finishAttempt(logId, AttemptOutcome.FAIL, fail.reason(), "{}");
                yield runs.markFailed(claimed.runId(), workerId, fail.reason());
            }
        };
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
