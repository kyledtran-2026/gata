package net.peaxy.gata.intake.security.access;

import net.peaxy.gata.intake.security.ApiPrincipal;
import net.peaxy.gata.intake.security.Level;

import java.util.UUID;

/**
 * The access rules of docs/intake/key-management-plan.md as one pure function: who is calling, who owns
 * the resource, the level the operation needs, and whether it needs a customer key. Both
 * {@link AccessInterceptor} and {@link AccessGuard} decide through it, so there is one place to read
 * and test the rules.
 *
 * <p>The switches are nested and exhaustive over two sealed types, so a new kind of caller or owner
 * does not compile until every combination has a decision.
 */
public final class AccessPolicy {

    public enum Decision {
        ALLOW,
        /** The resource is outside the key's reach: answered as if it did not exist. */
        NOT_FOUND,
        /** The key may know the resource but not do this to it. */
        FORBIDDEN
    }

    /** Whether project keys may perform the operation, or only customer and platform keys (decision D4). */
    public enum Holder {
        ANY_KEY,
        CUSTOMER_KEY
    }

    private AccessPolicy() {
    }

    public static Decision decide(ApiPrincipal caller, Owner owner, Level needed, Holder holder) {
        return switch (caller) {
            case ApiPrincipal.Platform p -> Decision.ALLOW;
            case ApiPrincipal.Customer c -> switch (owner) {
                case Owner.Shared s -> readOnly(needed);
                case Owner.OfCustomer o -> sameCustomer(o.customerId(), c.customerId(), c.level(), needed);
                case Owner.OfProject o -> sameCustomer(o.customerId(), c.customerId(), c.level(), needed);
            };
            case ApiPrincipal.Project p -> switch (owner) {
                case Owner.Shared s -> readOnly(needed);
                // A project key may read what its customer owns (the customer, its profiles), never change it.
                case Owner.OfCustomer o -> !o.customerId().equals(p.customerId()) ? Decision.NOT_FOUND
                        : holder == Holder.CUSTOMER_KEY ? Decision.FORBIDDEN
                        : readOnly(needed);
                // A sibling project is 404, not 403: a project key does not learn which projects exist.
                case Owner.OfProject o -> !o.projectId().equals(p.projectId()) ? Decision.NOT_FOUND
                        : holder == Holder.CUSTOMER_KEY ? Decision.FORBIDDEN
                        : level(p.level(), needed);
            };
        };
    }

    private static Decision sameCustomer(UUID owner, UUID caller, Level have, Level needed) {
        return owner.equals(caller) ? level(have, needed) : Decision.NOT_FOUND;
    }

    private static Decision readOnly(Level needed) {
        return needed == Level.READ ? Decision.ALLOW : Decision.FORBIDDEN;
    }

    private static Decision level(Level have, Level needed) {
        return have.covers(needed) ? Decision.ALLOW : Decision.FORBIDDEN;
    }
}
