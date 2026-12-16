package net.peaxy.gata.intake.security.access;

import java.util.Objects;
import java.util.UUID;

/**
 * Who a resource belongs to, as {@link TenantResolver} finds it. Sealed, so {@link AccessPolicy}
 * decides every kind of owner.
 */
public sealed interface Owner {

    /** Built-in profiles: readable by every key, writable by platform keys only. */
    record Shared() implements Owner {
    }

    /** Belongs to a customer as a whole: the customer itself, its own profiles, its API keys. */
    record OfCustomer(UUID customerId) implements Owner {
        public OfCustomer {
            Objects.requireNonNull(customerId, "customerId");
        }
    }

    /** Belongs to one project of a customer: documents, runs, chunks, sources, releases. */
    record OfProject(UUID customerId, UUID projectId) implements Owner {
        public OfProject {
            Objects.requireNonNull(customerId, "customerId");
            Objects.requireNonNull(projectId, "projectId");
        }
    }
}
