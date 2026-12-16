package net.peaxy.gata.intake.security;

import java.util.Optional;
import java.util.UUID;

/**
 * What authentication reads and writes in the database. {@link ApiKeyRepository} implements it;
 * {@link ApiKeyAuthenticator} depends on this interface alone, so its rules are unit-tested against
 * an in-memory store without a database or Spring context.
 */
public interface ApiKeyStore {

    /**
     * The key with this hash whose customer, and project for a project key, are not soft deleted;
     * revoked and expired keys included, so a refusal can be recorded against them.
     */
    Optional<StoredKey> findByHash(String sha256);

    /** Sets last_used_at to now. */
    void touch(UUID keyId);

    void recordEvent(KeyEventRecord event);
}
