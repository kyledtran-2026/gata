package net.peaxy.gata.intake.llm;

import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelServerLimiterTest {

    private static final URI BOX = URI.create("http://ml-box:8789/v1");
    private static final URI OTHER = URI.create("http://other-box:8789/v1");

    @Test
    void chatAndVisionOnOneUrlAreOneServer() {
        Map<URI, Integer> servers = ModelServerLimiter.servers(props(BOX, 2, URI.create(BOX + "/"), 2));

        assertEquals(Map.of(BOX, 2), servers, "a trailing slash does not make another server");
    }

    @Test
    void oneServerWithTwoCapacitiesStopsStartup() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> ModelServerLimiter.servers(props(BOX, 1, BOX, 2)));

        assertTrue(e.getMessage().contains("CHAT_CONCURRENCY"), e.getMessage());
    }

    @Test
    void differentUrlsAreSeparateServers() {
        ModelServerLimiter limiter = new ModelServerLimiter(props(BOX, 1, OTHER, 3));

        assertEquals(1, limiter.available(BOX));
        assertEquals(3, limiter.available(OTHER));
    }

    @Test
    void neverMoreCallsAtOnceThanPermits() throws Exception {
        ModelServerLimiter limiter = new ModelServerLimiter(Map.of(BOX, 2));
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> calls = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                calls.add(pool.submit(() -> limiter.call(BOX, () -> {
                    most.accumulateAndGet(inside.incrementAndGet(), Math::max);
                    sleep(5);
                    return inside.decrementAndGet();
                })));
            }
            for (Future<?> f : calls) {
                f.get(10, TimeUnit.SECONDS);
            }
        }
        assertEquals(2, most.get());
        assertEquals(2, limiter.available(BOX));
    }

    @Test
    void aCallInsideHeldWorkToTheSameServerTakesNoSecondPermit() {
        // One permit: a second acquire would wait forever, so finishing proves none was taken.
        ModelServerLimiter limiter = new ModelServerLimiter(Map.of(BOX, 1));

        String result = limiter.call(BOX, () -> limiter.call(URI.create(BOX + "/"), () -> "retry ran"));

        assertEquals("retry ran", result);
        assertEquals(1, limiter.available(BOX));
    }

    @Test
    void aCallToAnotherServerWhileHoldingAPermitIsRefused() {
        ModelServerLimiter limiter = new ModelServerLimiter(Map.of(BOX, 1, OTHER, 1));

        assertThrows(IllegalStateException.class, () -> limiter.call(BOX, () -> limiter.call(OTHER, () -> "x")));
        assertEquals(1, limiter.available(BOX), "the permit is released after the refusal");
    }

    @Test
    void waitersAreServedInArrivalOrder() throws Exception {
        ModelServerLimiter limiter = new ModelServerLimiter(Map.of(BOX, 1));
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Integer> order = Collections.synchronizedList(new ArrayList<>());
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            pool.submit(() -> limiter.call(BOX, () -> {
                holding.countDown();
                await(release);
                return null;
            }));
            holding.await();
            for (int i = 0; i < 5; i++) {
                int n = i;
                pool.submit(() -> limiter.call(BOX, () -> order.add(n)));
                // Each waiter is queued before the next one starts.
                waitUntil(() -> limiter.waiting(BOX) == n + 1);
            }
            release.countDown();
        }
        assertEquals(List.of(0, 1, 2, 3, 4), order);
    }

    @Test
    void anInterruptWhileWaitingIsACancellation() throws Exception {
        ModelServerLimiter limiter = new ModelServerLimiter(Map.of(BOX, 1));
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread holder = Thread.ofVirtual().start(() -> limiter.call(BOX, () -> {
            holding.countDown();
            await(release);
            return null;
        }));
        holding.await();
        Thread waiter = Thread.ofVirtual().start(() -> {
            try {
                limiter.call(BOX, () -> null);
            } catch (Throwable t) {
                thrown.set(t);
            }
        });
        waitUntil(() -> limiter.waiting(BOX) == 1);
        waiter.interrupt();
        waiter.join(5_000);
        release.countDown();
        holder.join(5_000);

        assertInstanceOf(CancellationException.class, thrown.get());
        assertEquals(1, limiter.available(BOX));
    }

    @Test
    void anUnknownServerIsRefused() {
        ModelServerLimiter limiter = new ModelServerLimiter(Map.of(BOX, 1));

        assertThrows(IllegalArgumentException.class, () -> limiter.call(OTHER, () -> "x"));
    }

    // ---------------------------------------------------------------- helpers

    private static LlmProperties props(URI chat, int chatCalls, URI vision, int visionCalls) {
        return new LlmProperties(settings(chat, chatCalls), settings(vision, visionCalls));
    }

    private static LlmProperties.ModelSettings settings(URI url, int maxConcurrentCalls) {
        return new LlmProperties.ModelSettings(url, "gemma4-12b", null, 0.0, null, null, null, 8192, null, Map.of(),
                2, Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofMinutes(10), DataSize.ofMegabytes(20),
                maxConcurrentCalls);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met within 5 s");
            }
            Thread.sleep(2);
        }
    }
}
