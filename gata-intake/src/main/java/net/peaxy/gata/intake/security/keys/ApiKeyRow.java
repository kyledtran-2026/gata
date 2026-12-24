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
 * @param ownerDisabled whether the key's customer, or its project for a project key, is disabled
 */
public record ApiKeyRow(UUID id, UUID customerId, @Nullable UUID projectId, KeyScope scope, Level level,
                        String title, @Nullable String description, String ownerContact, String keyPrefix,
                        List<String> allowedCidrs, @Nullable UUID replacesKeyId, Instant created,
                        String createdBy, Instant expiresAt, @Nullable Instant lastUsedAt,
                        @Nullable Instant revokedAt, @Nullable String revokedBy,
                        @Nullable RevokeReason revokeReason, @Nullable String revokeNote,
                        boolean ownerDisabled) {

    public ApiKeyRow {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(level, "level");
        allowedCidrs = allowedCidrs == null ? List.of() : List.copyOf(allowedCidrs);
    }

    /**
     * Revocation wins over expiry: a revoked key reads as revoked whenever it would have expired. Both
     * win over a disabled owner, because enabling the owner would not make the key work.
     */
    public KeyState state(Instant now) {
        if (revokedAt != null) {
            return KeyState.REVOKED;
        }
        if (!expiresAt.isAfter(now)) {
            return KeyState.EXPIRED;
        }
        return ownerDisabled ? KeyState.DISABLED : KeyState.ACTIVE;
    }

    public boolean revoked() {
        return revokedAt != null;
    }
}
