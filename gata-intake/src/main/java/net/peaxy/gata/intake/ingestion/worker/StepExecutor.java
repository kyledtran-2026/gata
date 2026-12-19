package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.ingestion.step.Step;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Runs pipeline steps on virtual threads, with a separate concurrency limit per step
 * (gata.worker.concurrency). Replaces AppThreadService, ThreadPoolService, ThreadPoolFactory and
 * ThreadPoolSettings.
 *
 * <p>There is no pool to size: each task gets its own virtual thread, and blocking calls (HTTP,
 * JDBC, sleeping while MinerU works) cost almost nothing. The semaphores are what limit load on
 * GPUs and LLM servers.
 */
public final class StepExecutor implements AutoCloseable {

    private final ExecutorService executor =
            Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("gata-step-", 0).factory());
    private final Map<Step, Semaphore> limits = new ConcurrentHashMap<>();
    private final Map<Step, Integer> configured;
    private final int defaultLimit;
    private final Duration shutdownTimeout;

    public StepExecutor(Map<Step, Integer> limitsByStep, int defaultLimit, Duration shutdownTimeout) {
        this.configured = limitsByStep.isEmpty() ? Map.of() : new EnumMap<>(limitsByStep);
        this.defaultLimit = defaultLimit;
        this.shutdownTimeout = shutdownTimeout;
    }

    /** Free slots for a step, so the poller claims no more runs than it can start right away. */
    public int available(Step step) {
        return semaphore(step).availablePermits();
    }

    /**
     * Starts the task if the step has a free slot.
     *
     * @return false if the step is at its limit or the executor is shutting down; the caller leaves
     *         the run for the next poll
     */
    public boolean trySubmit(Step step, Runnable task) {
        Semaphore slots = semaphore(step);
        if (!slots.tryAcquire()) {
            return false;
        }
        try {
            executor.execute(() -> {
                try {
                    task.run();
                } finally {
                    slots.release();
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            slots.release();
            return false;
        }
    }

    /** Running tasks for a step, for metrics. */
    public int running(Step step) {
        return limit(step) - available(step);
    }

    /**
     * Interrupts running steps and waits up to the shutdown timeout. Interrupting is safe: an
     * interrupted step leaves its run RUNNING with a lease that expires, and another instance
     * resumes it. Waiting instead could block shutdown for the length of a MinerU parse.
     */
    @Override
    public void close() {
        executor.shutdownNow();
        try {
            executor.awaitTermination(shutdownTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private Semaphore semaphore(Step step) {
        return limits.computeIfAbsent(step, s -> new Semaphore(limit(s)));
    }

    private int limit(Step step) {
        return configured.getOrDefault(step, defaultLimit);
    }
}
