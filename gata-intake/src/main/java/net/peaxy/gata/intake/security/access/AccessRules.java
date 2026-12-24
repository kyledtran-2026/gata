package net.peaxy.gata.intake.security.access;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/**
 * The check made before an admin API handler runs, from its access annotation and path variables.
 * Free of Spring MVC types, so it is unit-tested directly; {@link AccessInterceptor} only extracts
 * the annotations and variables.
 *
 * <p>Deny by default (decision D8): a handler without exactly one access annotation is refused to
 * every stored key. Platform keys still reach it, so a missing annotation never locks operators out,
 * and AccessRegistryTest fails the build before such a handler ships.
 */
@Component
public class AccessRules {

    private final AccessGuard guard;

    public AccessRules(AccessGuard guard) {
        this.guard = guard;
    }

    /**
     * @param handler       the handler's name, for messages
     * @param pathVariables the request's URI template variables
     */
    public void check(String handler, @Nullable Access access, @Nullable PlatformOnly platformOnly,
                      @Nullable Unscoped unscoped, Map<String, String> pathVariables) {
        int rules = (access == null ? 0 : 1) + (platformOnly == null ? 0 : 1) + (unscoped == null ? 0 : 1);
        if (rules != 1) {
            guard.requirePlatform("This endpoint has no access rule for stored keys");
            return;
        }
        if (platformOnly != null) {
            guard.requirePlatform();
        } else if (unscoped != null) {
            guard.requireLevel(unscoped.level());
        } else {
            String raw = pathVariables.get(access.param());
            if (raw == null) {
                // A wrong param name is a programming error that AccessRegistryTest catches; fail loudly.
                throw new IllegalStateException(handler + ": @Access names path variable '" + access.param()
                        + "', which the mapping does not have");
            }
            guard.require(access.type(), uuid(access.param(), raw), access.level(), access.holder(),
                    access.whileDisabled());
        }
    }

    /** Decided here, so the check never depends on argument binding failing later. */
    private static UUID uuid(String param, String raw) {
        try {
            UUID id = UUID.fromString(raw);
            // UUID.fromString accepts short forms such as "1-2-3-4-5"; only the canonical form is an id.
            if (!id.toString().equalsIgnoreCase(raw)) {
                throw new IllegalArgumentException();
            }
            return id;
        } catch (IllegalArgumentException e) {
            throw new AccessException.InvalidId(param, raw);
        }
    }
}
