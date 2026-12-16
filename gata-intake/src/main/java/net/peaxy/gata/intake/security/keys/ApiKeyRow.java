package net.peaxy.gata.intake.security.keys;

import net.peaxy.gata.intake.security.KeyScope;
import net.peaxy.gata.intake.security.Level;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One row of gata_api_keys as administration reads it: every column except the hash. The key text
 * is never stored, so it cannot appear here.
 *
 * @param keyPrefix    {@code gak_} and 8 characters, to recognize the key in lists and logs
 * @param allowedCidrs address ranges in the form Postgres stores them; empty means any address
 * @param createdBy    {@code config[n]} or the creating key's id
 */
public record ApiKeyRow(UUID id, UUID customerId, @Nullable UUID projectId, KeyScope scope, Level level,
                        String title, @Nullable String description, String ownerContact, String keyPrefix,
                        List<String> allowedCidrs, @Nullable UUID replacesKeyId, Instant created,
                        String createdBy, Instant expiresAt, @Nullable Instant lastUsedAt,
                        @Nullable Instant revokedAt, @Nullable String revokedBy,
                        @Nullable RevokeReason revokeReason, @Nullable String revokeNote) {

    public ApiKeyRow {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(level, "level");
        allowedCidrs = allowedCidrs == null ? List.of() : List.copyOf(allowedCidrs);
    }

    /** Revocation wins over expiry: a revoked key reads as revoked whenever it would have expired. */
    public KeyState state(Instant now) {
        if (revokedAt != null) {
            return KeyState.REVOKED;
        }
        return expiresAt.isAfter(now) ? KeyState.ACTIVE : KeyState.EXPIRED;
    }

    public boolean revoked() {
        return revokedAt != null;
    }
}
