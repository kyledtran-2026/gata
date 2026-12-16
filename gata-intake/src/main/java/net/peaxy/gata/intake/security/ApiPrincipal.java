package net.peaxy.gata.intake.security;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Who made an admin API request. Sealed, so every switch over it is exhaustive and a new kind of
 * caller fails to compile wherever it has to be handled.
 *
 * <p>Read it through {@link CurrentCaller}, never from the security context directly.
 */
public sealed interface ApiPrincipal {

    /** How logs and events name the key: {@code config[n]} for a platform key, the key id otherwise. */
    String keyRef();

    Level level();

    /** When the key stops working; null for platform keys, which change through configuration. */
    @Nullable Instant expiresAt();

    /**
     * A key from {@code gata.security.api-keys}. Named by its position in that list, so logs and
     * events identify it without containing it. Reaches everything.
     */
    record Platform(String keyRef) implements ApiPrincipal {

        public Platform {
            Objects.requireNonNull(keyRef, "keyRef");
        }

        @Override
        public Level level() {
            return Level.WRITE;
        }

        @Override
        public @Nullable Instant expiresAt() {
            return null;
        }
    }

    /** A stored key that reaches every project of one customer. */
    record Customer(UUID keyId, UUID customerId, Level level, Instant expiresAt) implements ApiPrincipal {

        public Customer {
            Objects.requireNonNull(keyId, "keyId");
            Objects.requireNonNull(customerId, "customerId");
            Objects.requireNonNull(level, "level");
            Objects.requireNonNull(expiresAt, "expiresAt");
        }

        @Override
        public String keyRef() {
            return keyId.toString();
        }
    }

    /** A stored key that reaches one project. */
    record Project(UUID keyId, UUID customerId, UUID projectId, Level level, Instant expiresAt)
            implements ApiPrincipal {

        public Project {
            Objects.requireNonNull(keyId, "keyId");
            Objects.requireNonNull(customerId, "customerId");
            Objects.requireNonNull(projectId, "projectId");
            Objects.requireNonNull(level, "level");
            Objects.requireNonNull(expiresAt, "expiresAt");
        }

        @Override
        public String keyRef() {
            return keyId.toString();
        }
    }
}
