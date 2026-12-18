package net.peaxy.gata.intake.llm;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/**
 * The limit on vision-model calls this instance makes at once, shared by every caller: image
 * descriptions (step 300), table re-extraction (step 310), and the test endpoints.
 *
 * <p>The vision server serves a fixed number of requests in parallel (llama.cpp {@code --parallel},
 * vLLM's batch). One semaphore per caller, each sized for the server, would let it see that many
 * requests per caller, and a request beyond its capacity waits on the server, holding an HTTP
 * connection and counting against the request timeout. One semaphore for all callers keeps the
 * waiting here, where it is cheap on a virtual thread.
 *
 * <p>Fair, so calls are served in the order they started waiting, across runs and steps: a run in
 * step 310 does not starve another run's step 300.
 */
@Component
public class VisionCallLimiter {

    private final Semaphore permits;

    /** @param permits calls at once ({@code gata.llm.vision.max-concurrent-calls}, VISION_CONCURRENCY) */
    public VisionCallLimiter(@Value("${gata.llm.vision.max-concurrent-calls:1}") int permits) {
        if (permits < 1) {
            throw new IllegalArgumentException("gata.llm.vision.max-concurrent-calls must be at least 1: " + permits);
        }
        this.permits = new Semaphore(permits, true);
    }

    /**
     * Runs {@code call} while holding one permit. A caller that retries inside {@code call} keeps
     * the permit for the retry, so a retry is not queued behind other work.
     *
     * @throws CancellationException when the thread is interrupted while waiting, as a step does
     *                               when it stops its remaining items
     */
    public <T> T call(Supplier<T> call) {
        try {
            permits.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Interrupted while waiting for a vision call");
        }
        try {
            return call.get();
        } finally {
            permits.release();
        }
    }
}