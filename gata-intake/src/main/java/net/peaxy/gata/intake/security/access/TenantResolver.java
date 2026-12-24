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

    /**
     * Which of the owner's levels is disabled: {@link ResourceType#CUSTOMER} (also when its project is
     * disabled too), {@link ResourceType#PROJECT}, or empty when both are enabled or the owner is shared.
     * Asked only for writes, so reads cost no second query. The default is for tests without disabled owners.
     */
    default Optional<ResourceType> disabledBy(Owner owner) {
        return Optional.empty();
    }
}
