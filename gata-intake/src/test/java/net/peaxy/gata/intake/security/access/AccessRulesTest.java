package net.peaxy.gata.intake.security.access;

import net.peaxy.gata.intake.security.Level;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Map;

import static net.peaxy.gata.intake.security.access.AccessFixtures.FOREIGN_RUN;
import static net.peaxy.gata.intake.security.access.AccessFixtures.MANUALS;
import static net.peaxy.gata.intake.security.access.AccessFixtures.MANUALS_RUN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The check before a handler runs, using annotations from real methods of a sample controller. */
class AccessRulesTest {

    private final AccessFixtures f = new AccessFixtures();
    private final AccessRules rules = new AccessRules(f.guard);

    @SuppressWarnings("unused")
    static final class SampleController {

        @Access(type = ResourceType.RUN, param = "runId", level = Level.WRITE)
        void retrigger() {
        }

        @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE,
                holder = AccessPolicy.Holder.CUSTOMER_KEY)
        void createSyncKey() {
        }

        @Access(type = ResourceType.PROJECT, param = "projectId", level = Level.WRITE, whileDisabled = true)
        void enable() {
        }

        @PlatformOnly
        void registerEmbeddingSpace() {
        }

        @Unscoped(level = Level.READ, reason = "project ids in the body are checked with AccessGuard")
        void search() {
        }

        void forgotten() {
        }

        @PlatformOnly
        @Unscoped(level = Level.READ, reason = "two rules")
        void twoRules() {
        }
    }

    @Test
    void accessResolvesThePathVariable() {
        f.caller.set(AccessFixtures.project(Level.WRITE));
        check("retrigger", Map.of("runId", MANUALS_RUN.toString()));
        assertThrows(AccessException.NotFound.class, () -> check("retrigger", Map.of("runId", FOREIGN_RUN.toString())));
    }

    @Test
    void customerOperationsRefuseProjectKeys() {
        f.caller.set(AccessFixtures.project(Level.WRITE));
        assertThrows(AccessException.Forbidden.class, () -> check("createSyncKey", Map.of("projectId", MANUALS.toString())));
        f.caller.set(AccessFixtures.customer(Level.WRITE));
        check("createSyncKey", Map.of("projectId", MANUALS.toString()));
    }

    @Test
    void onlyOperationsMarkedForItRunWhileTheProjectIsDisabled() {
        f.resolver.disabled.add(MANUALS);
        f.caller.set(AccessFixtures.customer(Level.WRITE));
        assertThrows(AccessException.Disabled.class, () -> check("retrigger", Map.of("runId", MANUALS_RUN.toString())));
        check("enable", Map.of("projectId", MANUALS.toString()));
    }

    @Test
    void platformOnlyAndUnscoped() {
        f.caller.set(AccessFixtures.customer(Level.READ));
        assertThrows(AccessException.Forbidden.class, () -> check("registerEmbeddingSpace", Map.of()));
        check("search", Map.of());
        f.caller.set(AccessFixtures.platform());
        check("registerEmbeddingSpace", Map.of());
    }

    @Test
    void handlersWithoutExactlyOneRuleAreForPlatformKeysOnly() {
        f.caller.set(AccessFixtures.customer(Level.WRITE));
        assertThrows(AccessException.Forbidden.class, () -> check("forgotten", Map.of()));
        assertThrows(AccessException.Forbidden.class, () -> check("twoRules", Map.of()));
        f.caller.set(AccessFixtures.platform());
        check("forgotten", Map.of());
        check("twoRules", Map.of());
    }

    @Test
    void anIdThatIsNotAUuidIs400BeforeAnyLookup() {
        f.caller.set(AccessFixtures.customer(Level.WRITE));
        AccessException.InvalidId e = assertThrows(AccessException.InvalidId.class,
                () -> check("retrigger", Map.of("runId", "not-a-uuid")));
        assertEquals("runId must be a UUID, not not-a-uuid", e.getMessage());
        assertThrows(AccessException.InvalidId.class, () -> check("retrigger", Map.of("runId", "1-2-3-4-5")),
                "short forms that UUID.fromString accepts are not ids");
    }

    @Test
    void aWrongParamNameFailsLoudly() {
        f.caller.set(AccessFixtures.platform());
        assertThrows(IllegalStateException.class, () -> check("retrigger", Map.of("id", MANUALS_RUN.toString())));
    }

    private void check(String methodName, Map<String, String> pathVariables) {
        Method m;
        try {
            m = SampleController.class.getDeclaredMethod(methodName);
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException(e);
        }
        rules.check(methodName, m.getAnnotation(Access.class), m.getAnnotation(PlatformOnly.class),
                m.getAnnotation(Unscoped.class), pathVariables);
    }
}
