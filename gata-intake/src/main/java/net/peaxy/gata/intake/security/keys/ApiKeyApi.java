package net.peaxy.gata.intake.security.keys;

import net.peaxy.gata.intake.security.KeyEvent;
import net.peaxy.gata.intake.security.KeyScope;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.keys.ApiKeyAdminStore.KeyEventRow;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Request and response bodies of key administration ({@link ApiKeyController},
 * {@link KeyInfoController}). Request fields are nullable: the service checks them, so a missing
 * field is a 400 that names it rather than a binding error.
 */
public final class ApiKeyApi {

    private ApiKeyApi() {
    }

    /**
     * @param projectId     required for a PROJECT key, absent for a CUSTOMER key
     * @param expiresAt     default now plus gata.security.keys.default-lifetime, but never later
     *                      than the creating key's own expiry
     * @param allowedCidrs  client address ranges; absent or empty means any address
     * @param replacesKeyId the key this one rotates; it stays valid until revoked with reason ROTATED
     */
    public record CreateRequest(@Nullable String title, @Nullable String description, @Nullable String ownerContact,
                                @Nullable KeyScope scope, @Nullable UUID projectId, @Nullable Level level,
                                @Nullable Instant expiresAt, @Nullable List<String> allowedCidrs,
                                @Nullable UUID replacesKeyId) {
    }

    /**
     * A null field is left as it is, as for customers and projects. An empty description clears it;
     * an empty allowedCidrs list allows any address.
     */
    public record UpdateRequest(@Nullable String title, @Nullable String description, @Nullable String ownerContact,
                                @Nullable List<String> allowedCidrs) {
    }

    public record RevokeRequest(@Nullable RevokeReason reason, @Nullable String note) {
    }

    /** A stored key as administration shows it: every field except the hash, never the key. */
    public record ApiKeyView(UUID id, UUID customerId, @Nullable UUID projectId, KeyScope scope, Level level,
                             KeyState state, String title, @Nullable String description, String ownerContact,
                             String keyPrefix, List<String> allowedCidrs, @Nullable UUID replacesKeyId,
                             Instant created, String createdBy, Instant expiresAt, @Nullable Instant lastUsedAt,
                             @Nullable Instant revokedAt, @Nullable String revokedBy,
                             @Nullable RevokeReason revokeReason, @Nullable String revokeNote) {

        public static ApiKeyView of(ApiKeyRow row, Instant now) {
            return new ApiKeyView(row.id(), row.customerId(), row.projectId(), row.scope(), row.level(),
                    row.state(now), row.title(), row.description(), row.ownerContact(), row.keyPrefix(),
                    row.allowedCidrs(), row.replacesKeyId(), row.created(), row.createdBy(), row.expiresAt(),
                    row.lastUsedAt(), row.revokedAt(), row.revokedBy(), row.revokeReason(), row.revokeNote());
        }
    }

    /**
     * The answer to a create: the only time the key text is returned. It is not stored, so it cannot
     * be shown again; a lost key is revoked and replaced.
     */
    public record CreatedKey(String key, ApiKeyView apiKey) {

        /** Never print the key, should the record end up in a log. */
        @Override
        public String toString() {
            return "CreatedKey[" + apiKey.keyPrefix() + "..., " + apiKey.id() + "]";
        }
    }

    public record KeyEventView(UUID id, KeyEvent event, @Nullable String actor, @Nullable String remoteAddr,
                               Map<String, String> details, Instant created) {

        static KeyEventView of(KeyEventRow row) {
            return new KeyEventView(row.id(), row.event(), row.actor(), row.remoteAddr(), row.details(),
                    row.created());
        }
    }

    /** Which key a request ran under. */
    public enum CallerScope { PLATFORM, CUSTOMER, PROJECT }

    /**
     * The calling key, for tools that check their configuration at startup.
     *
     * @param keyRef      {@code config[n]} or the key id, as request logs name it
     * @param title       the stored key's title; null for a platform key
     * @param keyPrefix   the stored key's prefix; null for a platform key
     * @param expiresAt   null for a platform key, which changes only through configuration
     * @param expiresSoon whether expiry is within gata.security.keys.expiry-warning
     */
    public record WhoAmI(CallerScope scope, Level level, String keyRef, @Nullable UUID customerId,
                         @Nullable UUID projectId, @Nullable String title, @Nullable String keyPrefix,
                         @Nullable Instant expiresAt, boolean expiresSoon) {
    }

    /**
     * One entry of gata.security.api-keys. Read only: platform keys change through configuration.
     *
     * @param ref        {@code config[n]}, by position, so reordering the entries renames them
     * @param form       {@code sha256} when configuration holds the hash, {@code plain} when it holds the key
     * @param hashPrefix first 12 hex characters of the key's SHA-256, to match an entry of deploy/.env
     * @param lastUsedAt latest PLATFORM_USED event; written at most once per event-resolution per instance
     * @param caller     whether this request ran under it
     */
    public record PlatformKeyView(String ref, String form, String hashPrefix, @Nullable Instant lastUsedAt,
                                  boolean caller) {
    }
}
