package net.peaxy.gata.intake.security.access;

import java.util.Optional;
import java.util.UUID;

/**
 * Who owns a resource. Empty when the resource does not exist, or belongs to a soft-deleted
 * customer or project: both read as 404.
 *
 * <p>An interface so {@link AccessGuard} and {@link AccessRules} are unit-tested without a database;
 * {@link JdbcTenantResolver} is the implementation.
 */
public interface TenantResolver {

    Optional<Owner> owner(ResourceType type, UUID id);
}
