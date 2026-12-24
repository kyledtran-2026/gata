package net.peaxy.gata.intake.security;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * What authentication needs of a stored key: who it is, what it reaches, and whether it may be used
 * now. Found by the hash of the presented key ({@link ApiKeyStore#findByHash}).
 *
 * @param owner        whether its customer and project let it be used
 * @param allowedCidrs address ranges in CIDR form; empty means any address
 */
public record StoredKey(UUID id, UUID customerId, @Nullable UUID projectId, KeyScope scope, Level level,
                        Instant expiresAt, @Nullable Instant revokedAt, OwnerState owner,
                        List<String> allowedCidrs) {

    public StoredKey {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(owner, "owner");
        if ((scope == KeyScope.PROJECT) != (projectId != null)) {
            throw new IllegalArgumentException("A PROJECT key has a project, a CUSTOMER key has none");
        }
        allowedCidrs = allowedCidrs == null ? List.of() : List.copyOf(allowedCidrs);
    }

    /** The principal the key authenticates as. */
    public ApiPrincipal principal() {
        return switch (scope) {
            case CUSTOMER -> new ApiPrincipal.Customer(id, customerId, level, expiresAt);
            case PROJECT -> new ApiPrincipal.Project(id, customerId, Objects.requireNonNull(projectId), level, expiresAt);
        };
    }
}
