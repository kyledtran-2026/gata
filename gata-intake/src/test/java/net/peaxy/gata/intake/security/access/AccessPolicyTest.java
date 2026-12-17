package net.peaxy.gata.intake.security.access;

import net.peaxy.gata.intake.security.ApiPrincipal;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.AccessPolicy.Decision;
import net.peaxy.gata.intake.security.access.AccessPolicy.Holder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;

import static net.peaxy.gata.intake.security.Level.READ;
import static net.peaxy.gata.intake.security.Level.WRITE;
import static net.peaxy.gata.intake.security.access.AccessPolicy.Decision.ALLOW;
import static net.peaxy.gata.intake.security.access.AccessPolicy.Decision.FORBIDDEN;
import static net.peaxy.gata.intake.security.access.AccessPolicy.Decision.NOT_FOUND;
import static net.peaxy.gata.intake.security.access.AccessPolicy.Holder.ANY_KEY;
import static net.peaxy.gata.intake.security.access.AccessPolicy.Holder.CUSTOMER_KEY;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The access table of docs/intake/key-management-plan.md, one row per case. */
class AccessPolicyTest {

    private static final Instant LATER = Instant.parse("2030-01-01T00:00:00Z");
    private static final UUID ACME = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID MANUALS = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID DRAWINGS = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    private static final UUID FOREIGN = UUID.fromString("00000000-0000-0000-0000-0000000000b1");

    private static final ApiPrincipal PLATFORM = new ApiPrincipal.Platform("config[0]");
    private static final ApiPrincipal CUSTOMER_READ = customer(READ);
    private static final ApiPrincipal CUSTOMER_WRITE = customer(WRITE);
    private static final ApiPrincipal PROJECT_READ = project(READ);
    private static final ApiPrincipal PROJECT_WRITE = project(WRITE);

    private static final Owner SHARED = new Owner.Shared();
    private static final Owner ACME_ITSELF = new Owner.OfCustomer(ACME);
    private static final Owner OTHER_CUSTOMER = new Owner.OfCustomer(OTHER);
    private static final Owner OWN_PROJECT = new Owner.OfProject(ACME, MANUALS);
    private static final Owner SIBLING_PROJECT = new Owner.OfProject(ACME, DRAWINGS);
    private static final Owner FOREIGN_PROJECT = new Owner.OfProject(OTHER, FOREIGN);

    static Stream<Arguments> cases() {
        return Stream.of(
                // Platform keys reach everything, whatever the holder rule.
                row(PLATFORM, SHARED, WRITE, ANY_KEY, ALLOW),
                row(PLATFORM, FOREIGN_PROJECT, WRITE, CUSTOMER_KEY, ALLOW),
                row(PLATFORM, OTHER_CUSTOMER, WRITE, CUSTOMER_KEY, ALLOW),

                // Shared resources: every key reads, no stored key writes.
                row(CUSTOMER_WRITE, SHARED, READ, ANY_KEY, ALLOW),
                row(CUSTOMER_WRITE, SHARED, WRITE, ANY_KEY, FORBIDDEN),
                row(PROJECT_READ, SHARED, READ, ANY_KEY, ALLOW),
                row(PROJECT_WRITE, SHARED, WRITE, ANY_KEY, FORBIDDEN),

                // Customer keys: their customer and every project of it, by level.
                row(CUSTOMER_READ, ACME_ITSELF, READ, ANY_KEY, ALLOW),
                row(CUSTOMER_READ, ACME_ITSELF, WRITE, CUSTOMER_KEY, FORBIDDEN),
                row(CUSTOMER_WRITE, ACME_ITSELF, WRITE, CUSTOMER_KEY, ALLOW),
                row(CUSTOMER_READ, OWN_PROJECT, READ, ANY_KEY, ALLOW),
                row(CUSTOMER_READ, OWN_PROJECT, WRITE, ANY_KEY, FORBIDDEN),
                row(CUSTOMER_WRITE, OWN_PROJECT, WRITE, ANY_KEY, ALLOW),
                row(CUSTOMER_WRITE, SIBLING_PROJECT, WRITE, CUSTOMER_KEY, ALLOW),

                // Another customer is invisible to customer keys, whatever the level.
                row(CUSTOMER_WRITE, OTHER_CUSTOMER, READ, ANY_KEY, NOT_FOUND),
                row(CUSTOMER_WRITE, FOREIGN_PROJECT, READ, ANY_KEY, NOT_FOUND),
                row(CUSTOMER_READ, FOREIGN_PROJECT, WRITE, ANY_KEY, NOT_FOUND),

                // Project keys: their project by level; their customer read-only; never customer operations.
                row(PROJECT_READ, OWN_PROJECT, READ, ANY_KEY, ALLOW),
                row(PROJECT_READ, OWN_PROJECT, WRITE, ANY_KEY, FORBIDDEN),
                row(PROJECT_WRITE, OWN_PROJECT, WRITE, ANY_KEY, ALLOW),
                row(PROJECT_WRITE, OWN_PROJECT, WRITE, CUSTOMER_KEY, FORBIDDEN),
                row(PROJECT_WRITE, OWN_PROJECT, READ, CUSTOMER_KEY, FORBIDDEN),
                row(PROJECT_READ, ACME_ITSELF, READ, ANY_KEY, ALLOW),
                row(PROJECT_WRITE, ACME_ITSELF, WRITE, ANY_KEY, FORBIDDEN),
                row(PROJECT_WRITE, ACME_ITSELF, READ, CUSTOMER_KEY, FORBIDDEN),

                // Sibling projects and other customers are invisible to project keys, before any level check.
                row(PROJECT_WRITE, SIBLING_PROJECT, READ, ANY_KEY, NOT_FOUND),
                row(PROJECT_WRITE, SIBLING_PROJECT, WRITE, CUSTOMER_KEY, NOT_FOUND),
                row(PROJECT_READ, OTHER_CUSTOMER, READ, ANY_KEY, NOT_FOUND),
                row(PROJECT_READ, FOREIGN_PROJECT, READ, ANY_KEY, NOT_FOUND));
    }

    @ParameterizedTest
    @MethodSource("cases")
    void decides(ApiPrincipal caller, Owner owner, Level needed, Holder holder, Decision expected) {
        assertEquals(expected, AccessPolicy.decide(caller, owner, needed, holder),
                () -> caller + " on " + owner + " needing " + needed + "/" + holder);
    }

    private static Arguments row(ApiPrincipal caller, Owner owner, Level needed, Holder holder, Decision expected) {
        return Arguments.of(caller, owner, needed, holder, expected);
    }

    private static ApiPrincipal customer(Level level) {
        return new ApiPrincipal.Customer(UUID.randomUUID(), ACME, level, LATER);
    }

    private static ApiPrincipal project(Level level) {
        return new ApiPrincipal.Project(UUID.randomUUID(), ACME, MANUALS, level, LATER);
    }
}
