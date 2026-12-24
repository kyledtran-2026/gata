package net.peaxy.gata.intake.security.access;

import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.AccessPolicy.Holder;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static net.peaxy.gata.intake.security.access.AccessFixtures.ACME;
import static net.peaxy.gata.intake.security.access.AccessFixtures.DRAWINGS;
import static net.peaxy.gata.intake.security.access.AccessFixtures.FOREIGN;
import static net.peaxy.gata.intake.security.access.AccessFixtures.FOREIGN_RUN;
import static net.peaxy.gata.intake.security.access.AccessFixtures.MANUALS;
import static net.peaxy.gata.intake.security.access.AccessFixtures.MANUALS_RUN;
import static net.peaxy.gata.intake.security.access.AccessFixtures.OTHER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccessGuardTest {

    private final AccessFixtures f = new AccessFixtures();

    @Test
    void aMissingResourceAndAForeignOneReadTheSame() {
        f.caller.set(AccessFixtures.customer(Level.WRITE));
        UUID missing = UUID.fromString("00000000-0000-0000-0000-00000000dead");
        AccessException.NotFound absent = assertThrows(AccessException.NotFound.class,
                () -> f.guard.require(ResourceType.RUN, missing, Level.READ, Holder.ANY_KEY));
        AccessException.NotFound foreign = assertThrows(AccessException.NotFound.class,
                () -> f.guard.require(ResourceType.RUN, FOREIGN_RUN, Level.READ, Holder.ANY_KEY));
        assertEquals("Run " + missing + " not found", absent.getMessage());
        assertEquals("Run " + FOREIGN_RUN + " not found", foreign.getMessage());
    }

    @Test
    void forbiddenSaysWhy() {
        f.caller.set(AccessFixtures.project(Level.READ));
        AccessException.Forbidden level = assertThrows(AccessException.Forbidden.class,
                () -> f.guard.require(ResourceType.RUN, MANUALS_RUN, Level.WRITE, Holder.ANY_KEY));
        assertEquals("This key has READ access; the operation needs WRITE", level.getMessage());

        f.caller.set(AccessFixtures.project(Level.WRITE));
        AccessException.Forbidden holder = assertThrows(AccessException.Forbidden.class,
                () -> f.guard.require(ResourceType.PROJECT, MANUALS, Level.WRITE, Holder.CUSTOMER_KEY));
        assertTrue(holder.getMessage().contains("customer key"));
    }

    @Test
    void aDisabledProjectIsReadableAndClosedToWrites() {
        f.resolver.disabled.add(MANUALS);
        f.caller.set(AccessFixtures.platform());

        f.guard.require(ResourceType.RUN, MANUALS_RUN, Level.READ, Holder.ANY_KEY);
        AccessException.Disabled e = assertThrows(AccessException.Disabled.class,
                () -> f.guard.require(ResourceType.RUN, MANUALS_RUN, Level.WRITE, Holder.ANY_KEY), "platform keys too");
        assertEquals("Project " + MANUALS + " is disabled; enable it first", e.getMessage());
        assertThrows(AccessException.Disabled.class, () -> f.guard.requireProject(MANUALS, Level.WRITE));
        f.guard.require(ResourceType.PROJECT, MANUALS, Level.WRITE, Holder.CUSTOMER_KEY, true);
        f.guard.requireProject(DRAWINGS, Level.WRITE);
    }

    @Test
    void aDisabledCustomerClosesItsProjectsAndIsNamedFirst() {
        f.resolver.disabled.add(ACME);
        f.resolver.disabled.add(MANUALS);
        f.caller.set(AccessFixtures.platform());

        assertEquals("Customer " + ACME + " is disabled; enable it first", assertThrows(AccessException.Disabled.class,
                () -> f.guard.requireProject(MANUALS, Level.WRITE)).getMessage());
        assertThrows(AccessException.Disabled.class, () -> f.guard.requireCustomer(ACME, Level.WRITE));
    }

    @Test
    void whoMayNotKnowOrChangeTheResourceDoesNotLearnThatItIsDisabled() {
        f.resolver.disabled.add(FOREIGN);
        f.resolver.disabled.add(MANUALS);
        f.caller.set(AccessFixtures.customer(Level.WRITE));
        assertThrows(AccessException.NotFound.class, () -> f.guard.requireProject(FOREIGN, Level.WRITE));
        f.caller.set(AccessFixtures.customer(Level.READ));
        assertThrows(AccessException.Forbidden.class, () -> f.guard.requireProject(MANUALS, Level.WRITE));
    }

    @Test
    void everyProjectInABodyMustPass() {
        f.caller.set(AccessFixtures.customer(Level.READ));
        f.guard.requireProjects(List.of(MANUALS, DRAWINGS, MANUALS), Level.READ);
        assertThrows(AccessException.NotFound.class,
                () -> f.guard.requireProjects(List.of(MANUALS, FOREIGN), Level.READ));
    }

    @Test
    void aNullProjectIdInABodyIsABadRequest() {
        f.caller.set(AccessFixtures.platform());
        List<UUID> withNull = new ArrayList<>(List.of(MANUALS));
        withNull.add(null);
        assertThrows(AccessException.InvalidId.class, () -> f.guard.requireProjects(withNull, Level.READ));
    }

    @Test
    void reachNeedsNoLookup() {
        f.caller.set(AccessFixtures.platform());
        assertEquals(new Scope(null, null), f.guard.reach());
        f.caller.set(AccessFixtures.customer(Level.READ));
        assertEquals(new Scope(ACME, null), f.guard.reach());
        f.caller.set(AccessFixtures.project(Level.WRITE));
        assertEquals(new Scope(ACME, MANUALS), f.guard.reach());
    }

    @Test
    void unscopedHandlersCheckOnlyTheLevel() {
        f.caller.set(AccessFixtures.project(Level.READ));
        f.guard.requireLevel(Level.READ);
        assertThrows(AccessException.Forbidden.class, () -> f.guard.requireLevel(Level.WRITE));
    }

    @Test
    void platformOnlyMeansConfiguredKeys() {
        f.caller.set(AccessFixtures.platform());
        f.guard.requirePlatform();
        f.caller.set(AccessFixtures.customer(Level.WRITE));
        assertThrows(AccessException.Forbidden.class, f.guard::requirePlatform);
    }

    @Test
    void scopeNarrowsListsToTheCaller() {
        f.caller.set(AccessFixtures.platform());
        assertEquals(new Scope(null, null), f.guard.scope(null, null));
        assertEquals(new Scope(OTHER, null), f.guard.scope(OTHER, null));

        f.caller.set(AccessFixtures.customer(Level.READ));
        assertEquals(new Scope(ACME, null), f.guard.scope(null, null), "a customer key sees its customer");
        assertEquals(new Scope(ACME, DRAWINGS), f.guard.scope(null, DRAWINGS));
        assertEquals(new Scope(ACME, MANUALS), f.guard.scope(ACME, MANUALS));

        f.caller.set(AccessFixtures.project(Level.READ));
        assertEquals(new Scope(ACME, MANUALS), f.guard.scope(null, null), "a project key sees its project");
        assertEquals(new Scope(ACME, MANUALS), f.guard.scope(ACME, null), "even when asking for its customer");
    }

    @Test
    void scopeRefusesFiltersOutsideTheCallersReach() {
        f.caller.set(AccessFixtures.customer(Level.READ));
        assertThrows(AccessException.NotFound.class, () -> f.guard.scope(OTHER, null));
        assertThrows(AccessException.NotFound.class, () -> f.guard.scope(null, FOREIGN));

        f.caller.set(AccessFixtures.project(Level.READ));
        assertThrows(AccessException.NotFound.class, () -> f.guard.scope(null, DRAWINGS), "a sibling project");

        f.caller.set(AccessFixtures.platform());
        assertThrows(AccessException.NotFound.class, () -> f.guard.scope(ACME, FOREIGN),
                "a project of another customer than the one asked for");
    }
}
