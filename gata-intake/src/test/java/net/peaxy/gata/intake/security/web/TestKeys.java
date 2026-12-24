package net.peaxy.gata.intake.security.web;

import net.peaxy.gata.intake.security.ApiKeyStore;
import net.peaxy.gata.intake.security.ApiKeys;
import net.peaxy.gata.intake.security.KeyEventRecord;
import net.peaxy.gata.intake.security.KeyScope;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.OwnerState;
import net.peaxy.gata.intake.security.StoredKey;
import net.peaxy.gata.intake.security.access.Owner;
import net.peaxy.gata.intake.security.access.ResourceType;
import net.peaxy.gata.intake.security.access.TenantResolver;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Two customers, three projects, their resources, and one key of every kind, for the web access
 * tests. The stored keys live in an in-memory {@link ApiKeyStore} and the owners in a map
 * {@link TenantResolver}, so the real filter, entry point, interceptor and exception handlers run
 * without a database.
 *
 * <p>Key texts are generated once per JVM. Expiry is relative to the moment the class loads,
 * because {@code ApiKeyAuthenticator} reads the system clock.
 */
public final class TestKeys implements ApiKeyStore, TenantResolver {

    public static final UUID ACME = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    public static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    public static final UUID MANUALS = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    public static final UUID DRAWINGS = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    public static final UUID FOREIGN = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    public static final UUID MANUALS_RUN = UUID.fromString("00000000-0000-0000-0000-000000000a11");
    public static final UUID DRAWINGS_RUN = UUID.fromString("00000000-0000-0000-0000-000000000a21");
    public static final UUID FOREIGN_RUN = UUID.fromString("00000000-0000-0000-0000-000000000b11");
    public static final UUID MANUALS_DOCUMENT = UUID.fromString("00000000-0000-0000-0000-000000000a1d");
    public static final UUID DRAWINGS_DOCUMENT = UUID.fromString("00000000-0000-0000-0000-000000000a2d");
    public static final UUID FOREIGN_DOCUMENT = UUID.fromString("00000000-0000-0000-0000-000000000b1d");
    public static final UUID BUILTIN_PROFILE = UUID.fromString("00000000-0000-0000-0000-00000000f001");
    public static final UUID ACME_API_KEY = UUID.fromString("00000000-0000-0000-0000-0000000ac001");
    public static final UUID OTHER_API_KEY = UUID.fromString("00000000-0000-0000-0000-0000000bc001");

    /** Configured as the key itself, and as {@code sha256:} of the key. */
    public static final String PLATFORM_PLAIN = "gpk_test-platform-plain-key";
    public static final String PLATFORM_HASHED = "gpk_test-platform-hashed-key";

    private static final Instant LOADED = Instant.now();
    /** Well past gata.security.keys.expiry-warning (P14D). */
    static final Instant LATER = LOADED.plus(Duration.ofDays(60));
    /** Within the expiry warning. */
    static final Instant SOON = LOADED.plus(Duration.ofDays(3));

    public static final String CUSTOMER_WRITE = ApiKeys.generate();
    public static final String CUSTOMER_READ = ApiKeys.generate();
    public static final String PROJECT_WRITE = ApiKeys.generate();
    public static final String PROJECT_READ = ApiKeys.generate();
    public static final String OTHER_CUSTOMER_WRITE = ApiKeys.generate();
    public static final String EXPIRING_SOON = ApiKeys.generate();
    public static final String REVOKED = ApiKeys.generate();
    public static final String EXPIRED = ApiKeys.generate();
    /** Works only from 10.0.0.0/8; MockMvc requests come from 127.0.0.1 unless a test says otherwise. */
    public static final String OFFICE_ONLY = ApiKeys.generate();
    /** Not revoked, but its customer is soft deleted. */
    public static final String OWNER_DELETED = ApiKeys.generate();
    /** Not revoked, but its customer is disabled. */
    public static final String OWNER_DISABLED = ApiKeys.generate();
    /** Well-formed, never stored. */
    public static final String UNKNOWN = ApiKeys.generate();

    private final Map<String, StoredKey> byHash = new HashMap<>();
    private final Map<String, Owner> owners = new HashMap<>();
    /** Events written through {@link #recordEvent}; tests clear it before each case. */
    public final List<KeyEventRecord> events = new CopyOnWriteArrayList<>();

    /** Projects a test has disabled, for the access checks; their keys keep their own state. Tests clear it. */
    public final Set<UUID> disabledProjects = ConcurrentHashMap.newKeySet();

    public TestKeys() {
        stored(CUSTOMER_WRITE, ACME, null, Level.WRITE, LATER, null, List.of());
        stored(CUSTOMER_READ, ACME, null, Level.READ, LATER, null, List.of());
        stored(PROJECT_WRITE, ACME, MANUALS, Level.WRITE, LATER, null, List.of());
        stored(PROJECT_READ, ACME, MANUALS, Level.READ, LATER, null, List.of());
        stored(OTHER_CUSTOMER_WRITE, OTHER, null, Level.WRITE, LATER, null, List.of());
        stored(EXPIRING_SOON, ACME, null, Level.READ, SOON, null, List.of());
        stored(REVOKED, ACME, null, Level.WRITE, LATER, LOADED.minus(Duration.ofHours(1)), List.of());
        stored(EXPIRED, ACME, null, Level.WRITE, LOADED.minus(Duration.ofHours(1)), null, List.of());
        stored(OFFICE_ONLY, ACME, null, Level.READ, LATER, null, List.of("10.0.0.0/8"));
        stored(OWNER_DELETED, ACME, null, Level.WRITE, LATER, null, OwnerState.DELETED, List.of());
        stored(OWNER_DISABLED, ACME, null, Level.WRITE, LATER, null, OwnerState.DISABLED, List.of());

        own(ResourceType.CUSTOMER, ACME, new Owner.OfCustomer(ACME));
        own(ResourceType.CUSTOMER, OTHER, new Owner.OfCustomer(OTHER));
        own(ResourceType.PROJECT, MANUALS, new Owner.OfProject(ACME, MANUALS));
        own(ResourceType.PROJECT, DRAWINGS, new Owner.OfProject(ACME, DRAWINGS));
        own(ResourceType.PROJECT, FOREIGN, new Owner.OfProject(OTHER, FOREIGN));
        own(ResourceType.RUN, MANUALS_RUN, new Owner.OfProject(ACME, MANUALS));
        own(ResourceType.RUN, DRAWINGS_RUN, new Owner.OfProject(ACME, DRAWINGS));
        own(ResourceType.RUN, FOREIGN_RUN, new Owner.OfProject(OTHER, FOREIGN));
        own(ResourceType.DOCUMENT, MANUALS_DOCUMENT, new Owner.OfProject(ACME, MANUALS));
        own(ResourceType.DOCUMENT, DRAWINGS_DOCUMENT, new Owner.OfProject(ACME, DRAWINGS));
        own(ResourceType.DOCUMENT, FOREIGN_DOCUMENT, new Owner.OfProject(OTHER, FOREIGN));
        own(ResourceType.QUESTION_PROFILE, BUILTIN_PROFILE, new Owner.Shared());
        own(ResourceType.API_KEY, ACME_API_KEY, new Owner.OfCustomer(ACME));
        own(ResourceType.API_KEY, OTHER_API_KEY, new Owner.OfCustomer(OTHER));
    }

    /** The stored key that a key text authenticates as. */
    public StoredKey key(String text) {
        return byHash.get(ApiKeys.sha256(text));
    }

    @Override
    public Optional<StoredKey> findByHash(String sha256) {
        return Optional.ofNullable(byHash.get(sha256));
    }

    @Override
    public void touch(UUID keyId) {
    }

    @Override
    public void recordEvent(KeyEventRecord event) {
        events.add(event);
    }

    @Override
    public Optional<Owner> owner(ResourceType type, UUID id) {
        return Optional.ofNullable(owners.get(type + "/" + id));
    }

    @Override
    public Optional<ResourceType> disabledBy(Owner owner) {
        return owner instanceof Owner.OfProject p && disabledProjects.contains(p.projectId())
                ? Optional.of(ResourceType.PROJECT) : Optional.empty();
    }

    private void stored(String text, UUID customerId, @Nullable UUID projectId, Level level, Instant expiresAt,
                        @Nullable Instant revokedAt, List<String> cidrs) {
        stored(text, customerId, projectId, level, expiresAt, revokedAt, OwnerState.LIVE, cidrs);
    }

    private void stored(String text, UUID customerId, @Nullable UUID projectId, Level level, Instant expiresAt,
                        @Nullable Instant revokedAt, OwnerState owner, List<String> cidrs) {
        KeyScope scope = projectId == null ? KeyScope.CUSTOMER : KeyScope.PROJECT;
        byHash.put(ApiKeys.sha256(text),
                new StoredKey(UUID.randomUUID(), customerId, projectId, scope, level, expiresAt, revokedAt, owner,
                        cidrs));
    }

    private void own(ResourceType type, UUID id, Owner owner) {
        owners.put(type + "/" + id, owner);
    }
}
