package net.peaxy.gata.intake.security.access;

import net.peaxy.gata.intake.security.ApiPrincipal;
import net.peaxy.gata.intake.security.CurrentCaller;
import net.peaxy.gata.intake.security.Level;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Two customers, three projects, and a caller that tests set directly. */
final class AccessFixtures {

    static final Instant LATER = Instant.parse("2030-01-01T00:00:00Z");
    static final UUID ACME = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    static final UUID MANUALS = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    static final UUID DRAWINGS = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    static final UUID FOREIGN = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    static final UUID MANUALS_RUN = UUID.fromString("00000000-0000-0000-0000-000000000a11");
    static final UUID FOREIGN_RUN = UUID.fromString("00000000-0000-0000-0000-000000000b11");
    static final UUID BUILTIN_PROFILE = UUID.fromString("00000000-0000-0000-0000-00000000f001");

    final MapResolver resolver = new MapResolver();
    final SettableCaller caller = new SettableCaller();
    final AccessGuard guard = new AccessGuard(caller, resolver);

    AccessFixtures() {
        resolver.put(ResourceType.CUSTOMER, ACME, new Owner.OfCustomer(ACME));
        resolver.put(ResourceType.CUSTOMER, OTHER, new Owner.OfCustomer(OTHER));
        resolver.put(ResourceType.PROJECT, MANUALS, new Owner.OfProject(ACME, MANUALS));
        resolver.put(ResourceType.PROJECT, DRAWINGS, new Owner.OfProject(ACME, DRAWINGS));
        resolver.put(ResourceType.PROJECT, FOREIGN, new Owner.OfProject(OTHER, FOREIGN));
        resolver.put(ResourceType.RUN, MANUALS_RUN, new Owner.OfProject(ACME, MANUALS));
        resolver.put(ResourceType.RUN, FOREIGN_RUN, new Owner.OfProject(OTHER, FOREIGN));
        resolver.put(ResourceType.QUESTION_PROFILE, BUILTIN_PROFILE, new Owner.Shared());
    }

    static ApiPrincipal platform() {
        return new ApiPrincipal.Platform("config[0]");
    }

    static ApiPrincipal customer(Level level) {
        return new ApiPrincipal.Customer(UUID.randomUUID(), ACME, level, LATER);
    }

    static ApiPrincipal project(Level level) {
        return new ApiPrincipal.Project(UUID.randomUUID(), ACME, MANUALS, level, LATER);
    }

    static final class MapResolver implements TenantResolver {

        private final Map<String, Owner> owners = new HashMap<>();
        /** Customers and projects a test has disabled. */
        final Set<UUID> disabled = new HashSet<>();

        void put(ResourceType type, UUID id, Owner owner) {
            owners.put(type + "/" + id, owner);
        }

        @Override
        public Optional<Owner> owner(ResourceType type, UUID id) {
            return Optional.ofNullable(owners.get(type + "/" + id));
        }

        @Override
        public Optional<ResourceType> disabledBy(Owner owner) {
            return switch (owner) {
                case Owner.Shared s -> Optional.empty();
                case Owner.OfCustomer o -> disabled.contains(o.customerId())
                        ? Optional.of(ResourceType.CUSTOMER) : Optional.empty();
                case Owner.OfProject o -> disabled.contains(o.customerId()) ? Optional.of(ResourceType.CUSTOMER)
                        : disabled.contains(o.projectId()) ? Optional.of(ResourceType.PROJECT) : Optional.empty();
            };
        }
    }

    static final class SettableCaller extends CurrentCaller {

        private ApiPrincipal principal;

        void set(ApiPrincipal principal) {
            this.principal = principal;
        }

        @Override
        public ApiPrincipal get() {
            if (principal == null) {
                throw new IllegalStateException("No caller set");
            }
            return principal;
        }
    }
}
