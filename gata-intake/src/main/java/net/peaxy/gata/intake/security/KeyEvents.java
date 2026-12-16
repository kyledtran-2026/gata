package net.peaxy.gata.intake.security;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Writes gata_api_key_events. Throttled kinds ({@link KeyEvent#throttled()}) are written at most once
 * per key and kind per {@code gata.security.keys.event-resolution}; request logs carry every call.
 *
 * <p>A failed write is logged and swallowed: losing an audit row must not turn a valid request into
 * an error, and a refused request is refused either way.
 *
 * <p>The throttle map holds one entry per key and kind that has had an event, so it is bounded by
 * the number of keys, not by the number of requests. Each instance throttles on its own, so N
 * instances write at most N rows per key and kind per resolution.
 */
@Component
public class KeyEvents {

    private static final Logger LOG = LoggerFactory.getLogger(KeyEvents.class);

    private final ApiKeyStore store;
    private final Duration resolution;
    private final Clock clock;
    private final Map<String, Instant> lastWritten = new ConcurrentHashMap<>();

    @Autowired
    public KeyEvents(ApiKeyStore store, ApiKeyProperties props) {
        this(store, props.keys().eventResolution(), Clock.systemUTC());
    }

    KeyEvents(ApiKeyStore store, Duration resolution, Clock clock) {
        this.store = store;
        this.resolution = resolution;
        this.clock = clock;
    }

    public void platformUsed(String keyRef, @Nullable String remoteAddr, String request) {
        record(new KeyEventRecord(null, keyRef, null, KeyEvent.PLATFORM_USED, null, remoteAddr,
                Map.of("request", request)));
    }

    public void refused(StoredKey key, KeyEvent event, @Nullable String remoteAddr, String request) {
        record(new KeyEventRecord(key.id(), key.id().toString(), key.customerId(), event, null, remoteAddr,
                Map.of("request", request)));
    }

    /** Writes the event, unless it is a throttled kind already written for this key within the resolution. */
    public void record(KeyEventRecord event) {
        if (event.event().throttled() && !due(event.keyRef() + '|' + event.event())) {
            return;
        }
        try {
            store.recordEvent(event);
        } catch (RuntimeException e) {
            LOG.warn("Could not record API key event {} for {}: {}", event.event(), event.keyRef(), e.getMessage());
        }
    }

    private boolean due(String throttleKey) {
        Instant now = clock.instant();
        AtomicBoolean due = new AtomicBoolean();
        lastWritten.compute(throttleKey, (k, last) -> {
            if (last == null || !now.isBefore(last.plus(resolution))) {
                due.set(true);
                return now;
            }
            return last;
        });
        return due.get();
    }
}
