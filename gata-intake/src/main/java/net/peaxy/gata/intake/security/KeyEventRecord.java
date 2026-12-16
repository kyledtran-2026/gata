package net.peaxy.gata.intake.security;

import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One row to write to gata_api_key_events.
 *
 * @param keyId      stored key, or null for a configured platform key
 * @param keyRef     key id as text, or {@code config[n]}
 * @param customerId customer of a stored key, or null for a platform key
 * @param actor      key that made an administrative change; null for authentication events
 * @param remoteAddr client address literal, or null when unknown
 * @param details    small string facts, stored as a JSON object
 */
public record KeyEventRecord(@Nullable UUID keyId, String keyRef, @Nullable UUID customerId, KeyEvent event,
                             @Nullable String actor, @Nullable String remoteAddr, Map<String, String> details) {

    public KeyEventRecord {
        Objects.requireNonNull(keyRef, "keyRef");
        Objects.requireNonNull(event, "event");
        if ((keyId == null) != (customerId == null)) {
            throw new IllegalArgumentException("A stored key's event has its customer; a platform key's has none");
        }
        details = details == null ? Map.of() : Map.copyOf(details);
    }
}
