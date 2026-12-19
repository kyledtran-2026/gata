package net.peaxy.gata.intake.llm;

import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/**
 * The limit on model calls this instance makes at once, per model server: one fair semaphore per
 * base URL, shared by every caller of that server (pipeline steps, previews, split words, test
 * endpoints).
 *
 * <p><b>Why per server.</b> A model server serves a fixed number of requests in parallel (vLLM's
 * batch, llama.cpp {@code --parallel}). A request beyond that waits on the server, holding an HTTP
 * connection and counting against the request timeout. A limit per caller lets the server see the
 * sum of all of them. One limit per server keeps the waiting here, where it is cheap on a virtual
 * thread. Chat and vision configured with the same URL are one server and share one semaphore.
 *
 * <p><b>Fair</b>, so calls are served in the order they started waiting, across runs, steps, and
 * roles: a run's step 310 does not starve another run's step 300.
 *
 * <p><b>Holding a permit across calls.</b> {@link #call} binds the server it holds a permit for to
 * the thread for the duration of the work. A call to the same server inside that work runs without
 * taking a second permit, so a caller can hold one permit for an item's first call and its retry,
 * and time the item from the moment it got the permit. A call to another server inside it is refused:
 * holding one server's permit while waiting for another's is how two callers deadlock.
 */
@Component
public class ModelServerLimiter {

    /** The server whose permit the current thread holds, for the duration of {@link #call}. */
    private static final ScopedValue<URI> HELD = ScopedValue.newInstance();

    private final Map<URI, Semaphore> permits;

    /** The constructor Spring uses; the other one, from a map, is for tests. */
    @Autowired
    public ModelServerLimiter(LlmProperties props) {
        this(servers(props));
    }

    /** @param permitsByServer calls at once per server base URL */
    ModelServerLimiter(Map<URI, Integer> permitsByServer) {
        Map<URI, Semaphore> out = new LinkedHashMap<>();
        permitsByServer.forEach((server, n) -> {
            if (n < 1) {
                throw new IllegalArgumentException("max-concurrent-calls of " + server + " must be at least 1: " + n);
            }
            out.put(key(server), new Semaphore(n, true));
        });
        this.permits = Map.copyOf(out);
    }

    /**
     * Permits per server from the chat and vision settings. Chat and vision with the same URL are one
     * server, so they must agree on its capacity; two values would leave it unclear which one the
     * server can take, and startup fails with both named.
     */
    static Map<URI, Integer> servers(LlmProperties props) {
        Map<URI, Integer> out = new LinkedHashMap<>();
        out.put(key(props.chat().url()), props.chat().maxConcurrentCalls());
        URI vision = key(props.vision().url());
        Integer chat = out.get(vision);
        if (chat != null && chat != props.vision().maxConcurrentCalls()) {
            throw new IllegalStateException(("gata.llm.chat and gata.llm.vision use the same server %s with "
                    + "different max-concurrent-calls (%d and %d). It is one server: set both to the number of "
                    + "requests it serves in parallel (CHAT_CONCURRENCY and VISION_CONCURRENCY).")
                    .formatted(vision, chat, props.vision().maxConcurrentCalls()));
        }
        out.putIfAbsent(vision, props.vision().maxConcurrentCalls());
        return out;
    }

    /**
     * Runs {@code work} while holding one permit of {@code server}. Inside {@code work}, calls to the
     * same server take no further permit.
     *
     * @throws CancellationException    when the thread is interrupted while waiting, as a step does
     *                                  when it stops its remaining items
     * @throws IllegalStateException    when the thread already holds a permit of another server
     * @throws IllegalArgumentException when {@code server} is not a configured model server
     */
    public <T> T call(URI server, Supplier<T> work) {
        URI key = key(server);
        if (HELD.isBound()) {
            if (HELD.get().equals(key)) {
                return work.get();
            }
            throw new IllegalStateException("A call to " + key + " while holding a permit of " + HELD.get()
                    + ": hold one server's permit at a time, or two callers can wait on each other");
        }
        Semaphore semaphore = semaphore(key);
        try {
            semaphore.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Interrupted while waiting for a call to " + key);
        }
        try {
            return ScopedValue.where(HELD, key).call(work::get);
        } finally {
            semaphore.release();
        }
    }

    /** Free permits of a server, for metrics and tests. */
    public int available(URI server) {
        return semaphore(key(server)).availablePermits();
    }

    /** Callers waiting for a permit of a server, for metrics and tests; an estimate, as Semaphore gives it. */
    public int waiting(URI server) {
        return semaphore(key(server)).getQueueLength();
    }

    private Semaphore semaphore(URI key) {
        Semaphore semaphore = permits.get(key);
        if (semaphore == null) {
            throw new IllegalArgumentException("Not a configured model server: " + key + " (configured: "
                    + permits.keySet() + ")");
        }
        return semaphore;
    }

    /**
     * A server's identity: the base URL normalized, without a trailing slash, so
     * {@code http://box:8789/v1} and {@code http://box:8789/v1/} are one server.
     */
    static URI key(URI url) {
        String s = url.normalize().toString();
        return URI.create(s.endsWith("/") ? s.substring(0, s.length() - 1) : s);
    }
}
