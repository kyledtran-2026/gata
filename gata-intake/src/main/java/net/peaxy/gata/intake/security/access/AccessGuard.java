package net.peaxy.gata.intake.security.access;

import net.peaxy.gata.intake.security.ApiPrincipal;
import net.peaxy.gata.intake.security.CurrentCaller;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.AccessPolicy.Holder;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.UUID;

/**
 * Access checks for code that runs inside a handler: lists, request bodies naming projects, uploads
 * whose project is inside the file. {@link AccessRules} uses the same methods before a handler runs,
 * so there is one implementation of every check, and every decision goes through {@link AccessPolicy}.
 *
 * <p>Services call this rather than comparing ids with the caller themselves
 * (docs/intake/tenancy-readiness.md, R5).
 */
@Component
public class AccessGuard {

    private final CurrentCaller caller;
    private final TenantResolver resolver;

    public AccessGuard(CurrentCaller caller, TenantResolver resolver) {
        this.caller = caller;
        this.resolver = resolver;
    }

    public ApiPrincipal caller() {
        return caller.get();
    }

    /** {@link #require(ResourceType, UUID, Level, Holder, boolean)} for operations closed while the owner is disabled. */
    public Owner require(ResourceType type, UUID id, Level level, Holder holder) {
        return require(type, id, level, holder, false);
    }

    /**
     * The resource's owner, if the caller may perform an operation needing {@code level} on it. Whether
     * the owner is disabled is looked at last, so a caller that may not know the resource learns
     * nothing from it.
     *
     * @param whileDisabled whether a WRITE is open while the owner is disabled ({@link Access#whileDisabled})
     * @throws AccessException.NotFound  the resource does not exist or is outside the caller's reach
     * @throws AccessException.Forbidden the caller may know the resource but not do this to it
     * @throws AccessException.Disabled  a WRITE while the resource's customer or project is disabled
     */
    public Owner require(ResourceType type, UUID id, Level level, Holder holder, boolean whileDisabled) {
        ApiPrincipal who = caller.get();
        Owner owner = resolver.owner(type, id).orElseThrow(() -> new AccessException.NotFound(type, id));
        switch (AccessPolicy.decide(who, owner, level, holder)) {
            case ALLOW -> {
            }
            case NOT_FOUND -> throw new AccessException.NotFound(type, id);
            case FORBIDDEN -> throw new AccessException.Forbidden(forbidden(who, type, level, holder));
        }
        if (level == Level.WRITE && !whileDisabled) {
            resolver.disabledBy(owner).ifPresent(disabled -> {
                throw new AccessException.Disabled(disabled, ownerId(owner, disabled));
            });
        }
        return owner;
    }

    private static UUID ownerId(Owner owner, ResourceType level) {
        return switch (owner) {
            case Owner.Shared s -> throw new IllegalStateException("A shared resource has no owner to disable");
            case Owner.OfCustomer o -> o.customerId();
            case Owner.OfProject o -> level == ResourceType.CUSTOMER ? o.customerId() : o.projectId();
        };
    }

    public Owner.OfProject requireProject(UUID projectId, Level level) {
        // The PROJECT query always selects the project's own id, so its owner is always OfProject.
        return (Owner.OfProject) require(ResourceType.PROJECT, projectId, level, Holder.ANY_KEY);
    }

    /**
     * Every project must pass; the first that does not ends the request. Duplicates are checked once.
     * A null entry is 400, not a lookup of "Project null".
     */
    public void requireProjects(Collection<UUID> projectIds, Level level) {
        for (UUID projectId : new LinkedHashSet<>(projectIds)) {
            if (projectId == null) {
                throw new AccessException.InvalidId("projectIds", "null");
            }
            requireProject(projectId, level);
        }
    }

    public void requireCustomer(UUID customerId, Level level) {
        require(ResourceType.CUSTOMER, customerId, level, Holder.ANY_KEY);
    }

    /** For {@link Unscoped} handlers: only the level, because the path names no resource. */
    public void requireLevel(Level level) {
        ApiPrincipal who = caller.get();
        if (!who.level().covers(level)) {
            throw new AccessException.Forbidden("This key has " + who.level() + " access; the operation needs " + level);
        }
    }

    public void requirePlatform() {
        requirePlatform("Only platform keys may perform this operation");
    }

    public void requirePlatform(String reason) {
        if (!(caller.get() instanceof ApiPrincipal.Platform)) {
            throw new AccessException.Forbidden(reason);
        }
    }

    /**
     * The rows a list may return, given the filters the request asked for. Requested ids are checked
     * first (404 if outside the caller's reach), then narrowed to the caller: a customer key to its
     * customer, a project key to its project, whatever was asked.
     */
    public Scope scope(@Nullable UUID customerId, @Nullable UUID projectId) {
        if (projectId != null) {
            Owner.OfProject project = requireProject(projectId, Level.READ);
            if (customerId != null && !customerId.equals(project.customerId())) {
                // A project of another customer than the one asked for: no rows exist for that pair.
                throw new AccessException.NotFound(ResourceType.PROJECT, projectId);
            }
        } else if (customerId != null) {
            requireCustomer(customerId, Level.READ);
        }
        Scope reach = reach();
        return new Scope(reach.customerId() != null ? reach.customerId() : customerId,
                reach.projectId() != null ? reach.projectId() : projectId);
    }

    /**
     * Everything the caller can reach, without a database call: nothing restricted for a platform
     * key, its customer for a customer key, its customer and project for a project key. For lists
     * that take no filters, such as the customer list.
     */
    public Scope reach() {
        return switch (caller.get()) {
            case ApiPrincipal.Platform p -> new Scope(null, null);
            case ApiPrincipal.Customer c -> new Scope(c.customerId(), null);
            case ApiPrincipal.Project p -> new Scope(p.customerId(), p.projectId());
        };
    }

    private static String forbidden(ApiPrincipal who, ResourceType type, Level level, Holder holder) {
        if (holder == Holder.CUSTOMER_KEY && who instanceof ApiPrincipal.Project) {
            return "This operation needs a customer key; project keys cannot perform it";
        }
        if (!who.level().covers(level)) {
            return "This key has " + who.level() + " access; the operation needs " + level;
        }
        return "This key cannot change this " + type.label().toLowerCase(Locale.ROOT);
    }
}
