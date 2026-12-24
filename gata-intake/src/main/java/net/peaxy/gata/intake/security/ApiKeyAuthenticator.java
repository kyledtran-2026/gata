package net.peaxy.gata.intake.security;

import net.peaxy.gata.intake.security.ApiKeyProperties.ConfiguredKey;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Decides who an X-API-Key value is (docs/intake/key-management-plan.md, "Authentication").
 * Free of servlet types, so every rule is unit-tested with an in-memory {@link ApiKeyStore}; {@link ApiKeyAuthenticationFilter}
 * only moves the result into the security context.
 *
 * <p>Order of checks:
 * <ol>
 *   <li>Configured platform keys, compared as SHA-256 digests in constant time against every entry.
 *       Checked before the database, so platform keys keep working when the database or the keys
 *       table does not: they are the break-glass access.</li>
 *   <li>Stored keys ({@code gak_...}), found by their hash in one indexed query. Text of any other
 *       form is refused without a query.</li>
 * </ol>
 *
 * <p>Every refusal looks the same to the caller (empty result, so the entry point answers 401). Why
 * a known key was refused is recorded in gata_api_key_events for operators.
 *
 * <p>No cache: a revocation takes effect on the key's next request. A database error while looking
 * up a stored key propagates and becomes a 500, rather than a 401 that would look like a bad key.
 */
@Component
public class ApiKeyAuthenticator {

    private static final Logger LOG = LoggerFactory.getLogger(ApiKeyAuthenticator.class);

    private final List<ConfiguredKey> configured;
    private final ApiKeyStore store;
    private final KeyEvents events;
    private final Duration lastUsedResolution;
    private final Clock clock;
    private final Map<UUID, Instant> lastTouched = new ConcurrentHashMap<>();

    @Autowired
    public ApiKeyAuthenticator(ApiKeyProperties props, ApiKeyStore store, KeyEvents events) {
        this(props.configuredKeys(), store, events, props.keys().lastUsedResolution(), Clock.systemUTC());
        long plain = configured.stream().filter(k -> !k.hashed()).count();
        if (plain > 0) {
            // The keys themselves are never logged, only how many are configured as plain text.
            LOG.warn("{} of {} entries in gata.security.api-keys are plain keys; configure their sha256: form "
                    + "(scripts/new-api-key.ps1) so the configuration holds no usable key", plain, configured.size());
        }
    }

    ApiKeyAuthenticator(List<ConfiguredKey> configured, ApiKeyStore store, KeyEvents events,
                        Duration lastUsedResolution, Clock clock) {
        this.configured = List.copyOf(configured);
        this.store = store;
        this.events = events;
        this.lastUsedResolution = lastUsedResolution;
        this.clock = clock;
    }

    /**
     * @param presented  the X-API-Key header value, already stripped
     * @param remoteAddr client address literal after forwarded headers, or null
     * @param request    method and path, recorded with refusals and platform use
     */
    public Optional<ApiPrincipal> authenticate(String presented, @Nullable String remoteAddr, String request) {
        if (presented == null || presented.isEmpty()) {
            return Optional.empty();
        }
        String hex = ApiKeys.sha256(presented);
        String platform = platformRef(HexFormat.of().parseHex(hex));
        if (platform != null) {
            events.platformUsed(platform, remoteAddr, request);
            return Optional.of(new ApiPrincipal.Platform(platform));
        }
        if (!ApiKeys.looksLikeKey(presented)) {
            return Optional.empty();
        }
        Optional<StoredKey> found = store.findByHash(hex);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        StoredKey key = found.get();
        Instant now = clock.instant();
        // A delete revokes its keys, so DELETED alone means a key created while the delete ran.
        if (key.revokedAt() != null || key.owner() == OwnerState.DELETED) {
            events.refused(key, KeyEvent.REFUSED_REVOKED, remoteAddr, request);
            return Optional.empty();
        }
        if (!now.isBefore(key.expiresAt())) {
            events.refused(key, KeyEvent.REFUSED_EXPIRED, remoteAddr, request);
            return Optional.empty();
        }
        if (key.owner() == OwnerState.DISABLED) {
            events.refused(key, KeyEvent.REFUSED_DISABLED, remoteAddr, request);
            return Optional.empty();
        }
        if (!addressAllowed(key, remoteAddr)) {
            events.refused(key, KeyEvent.REFUSED_ADDRESS, remoteAddr, request);
            return Optional.empty();
        }
        touchIfDue(key.id(), now);
        return Optional.of(key.principal());
    }

    /**
     * Compares against every configured key without stopping at a match. The comparison is between
     * SHA-256 digests, so its timing tells a caller nothing about the bytes of a configured key.
     */
    private @Nullable String platformRef(byte[] digest) {
        String ref = null;
        for (ConfiguredKey key : configured) {
            boolean equal = MessageDigest.isEqual(key.sha256(), digest);
            if (equal && ref == null) {
                ref = key.ref();
            }
        }
        return ref;
    }

    private static boolean addressAllowed(StoredKey key, @Nullable String remoteAddr) {
        if (key.allowedCidrs().isEmpty()) {
            return true;
        }
        if (remoteAddr == null) {
            return false;
        }
        for (String cidr : key.allowedCidrs()) {
            try {
                if (AddressRange.parse(cidr).contains(remoteAddr)) {
                    return true;
                }
            } catch (IllegalArgumentException e) {
                // The column is CIDR[], so Postgres has validated every entry; skip rather than fail open.
                LOG.warn("Key {}: ignoring unreadable allowed range {}", key.id(), cidr);
            }
        }
        return false;
    }

    /** last_used_at is written at most once per resolution per key, so polling clients do not write on every request. */
    private void touchIfDue(UUID keyId, Instant now) {
        AtomicBoolean due = new AtomicBoolean();
        lastTouched.compute(keyId, (k, last) -> {
            if (last == null || !now.isBefore(last.plus(lastUsedResolution))) {
                due.set(true);
                return now;
            }
            return last;
        });
        if (due.get()) {
            try {
                store.touch(keyId);
            } catch (RuntimeException e) {
                LOG.warn("Could not record last use of API key {}: {}", keyId, e.getMessage());
            }
        }
    }
}
