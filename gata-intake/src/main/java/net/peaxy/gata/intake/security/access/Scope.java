package net.peaxy.gata.intake.security.access;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * The rows a list query may return, from {@link AccessGuard#scope}. A null field does not restrict:
 * {@code Scope(null, null)} is everything, which only a platform key that asked for no filter gets.
 *
 * <p>Queries apply both fields, for example:
 * <pre>{@code
 * WHERE (CAST(:customerId AS uuid) IS NULL OR p.customer_id = :customerId)
 *   AND (CAST(:projectId AS uuid) IS NULL OR p.id = :projectId)
 * }</pre>
 */
public record Scope(@Nullable UUID customerId, @Nullable UUID projectId) {

    public boolean unrestricted() {
        return customerId == null && projectId == null;
    }
}
