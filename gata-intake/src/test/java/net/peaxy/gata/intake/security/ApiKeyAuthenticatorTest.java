package net.peaxy.gata.intake.security;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rules of docs/intake/key-management-plan.md, "Authentication", against an in-memory store. */
class ApiKeyAuthenticatorTest {

    private static final String PLATFORM_KEY = "dev-platform-key";
    private static final String HASHED_PLATFORM_KEY = "second-platform-key";
    private static final UUID ACME = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID MANUALS = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final String REQUEST = "GET /api/v1/projects";

    private final FakeStore store = new FakeStore();
    private final MutableClock clock = new MutableClock(Instant.parse("2027-01-01T00:00:00Z"));
    private final ApiKeyAuthenticator authenticator = new ApiKeyAuthenticator(
            new ApiKeyProperties(List.of(PLATFORM_KEY, "sha256:" + ApiKeys.sha256(HASHED_PLATFORM_KEY)), null)
                    .configuredKeys(),
            store, new KeyEvents(store, Duration.ofMinutes(1), clock), Duration.ofMinutes(1), clock);

    @Test
    void configuredKeysArePlatformKeysByPosition() {
        assertEquals(Optional.of(new ApiPrincipal.Platform("config[0]")), authenticate(PLATFORM_KEY));
        assertEquals(Optional.of(new ApiPrincipal.Platform("config[1]")), authenticate(HASHED_PLATFORM_KEY));
        assertEquals(List.of(KeyEvent.PLATFORM_USED, KeyEvent.PLATFORM_USED), store.eventKinds());
        assertTrue(store.lookups.isEmpty(), "platform keys never reach the database");
    }

    @Test
    void textThatIsNotAKeyIsRefusedWithoutALookup() {
        assertEquals(Optional.empty(), authenticate("nope"));
        assertEquals(Optional.empty(), authenticate("gsk_" + "a".repeat(43)));
        assertEquals(Optional.empty(), authenticate(""));
        assertTrue(store.lookups.isEmpty());
        assertTrue(store.events.isEmpty());
    }

    @Test
    void anUnknownKeyIsRefusedWithoutAnEvent() {
        assertEquals(Optional.empty(), authenticate(ApiKeys.generate()));
        assertEquals(1, store.lookups.size());
        assertTrue(store.events.isEmpty(), "nothing is known about it to record against");
    }

    @Test
    void customerAndProjectKeysAuthenticateAsTheirPrincipal() {
        String customerKey = store.add(KeyScope.CUSTOMER, null, Level.WRITE, clock.instant().plus(Duration.ofDays(30)),
                null, List.of());
        String projectKey = store.add(KeyScope.PROJECT, MANUALS, Level.READ, clock.instant().plus(Duration.ofDays(30)),
                null, List.of());

        ApiPrincipal customer = authenticate(customerKey).orElseThrow();
        ApiPrincipal.Customer c = assertInstanceOf(ApiPrincipal.Customer.class, customer);
        assertEquals(ACME, c.customerId());
        assertEquals(Level.WRITE, c.level());

        ApiPrincipal.Project p = assertInstanceOf(ApiPrincipal.Project.class, authenticate(projectKey).orElseThrow());
        assertEquals(MANUALS, p.projectId());
        assertEquals(Level.READ, p.level());
        assertTrue(store.events.isEmpty());
    }

    @Test
    void revokedExpiredAndWrongAddressAreRefusedAndRecorded() {
        Instant later = clock.instant().plus(Duration.ofDays(30));
        String revoked = store.add(KeyScope.CUSTOMER, null, Level.WRITE, later, clock.instant(), List.of());
        String expired = store.add(KeyScope.CUSTOMER, null, Level.WRITE, clock.instant(), null, List.of());
        String fenced = store.add(KeyScope.CUSTOMER, null, Level.WRITE, later, null, List.of("10.0.0.0/8"));

        assertEquals(Optional.empty(), authenticate(revoked));
        assertEquals(Optional.empty(), authenticate(expired), "a key is expired from its expires_at on");
        assertEquals(Optional.empty(), authenticate(fenced, "192.0.2.1"));
        assertEquals(Optional.empty(), authenticate(fenced, null), "no address cannot be inside a range");
        assertTrue(authenticate(fenced, "10.20.30.40").isPresent());

        assertEquals(List.of(KeyEvent.REFUSED_REVOKED, KeyEvent.REFUSED_EXPIRED, KeyEvent.REFUSED_ADDRESS),
                store.eventKinds(), "the second wrong-address refusal of the same key is throttled");
        assertEquals(REQUEST, store.events.getFirst().details().get("request"));
        assertEquals("192.0.2.1", store.events.get(2).remoteAddr());
    }

    @Test
    void aKeyOfADeletedOwnerIsRefusedAndRecordedEvenWhenItWasNotRevoked() {
        String key = store.add(KeyScope.PROJECT, MANUALS, Level.READ, clock.instant().plus(Duration.ofDays(30)), null,
                OwnerState.DELETED, List.of());

        assertEquals(Optional.empty(), authenticate(key));
        assertEquals(List.of(KeyEvent.REFUSED_REVOKED), store.eventKinds());
        assertTrue(store.touches.isEmpty(), "a refused key was not used");
    }

    @Test
    void aKeyOfADisabledOwnerIsRefusedAsDisabledUnlessItIsAlsoRevokedOrExpired() {
        Instant later = clock.instant().plus(Duration.ofDays(30));
        assertEquals(Optional.empty(), authenticate(
                store.add(KeyScope.CUSTOMER, null, Level.WRITE, later, null, OwnerState.DISABLED, List.of())));
        assertEquals(Optional.empty(), authenticate(
                store.add(KeyScope.CUSTOMER, null, Level.WRITE, later, clock.instant(), OwnerState.DISABLED, List.of())));
        assertEquals(Optional.empty(), authenticate(
                store.add(KeyScope.CUSTOMER, null, Level.WRITE, clock.instant(), null, OwnerState.DISABLED, List.of())));

        assertEquals(List.of(KeyEvent.REFUSED_DISABLED, KeyEvent.REFUSED_REVOKED, KeyEvent.REFUSED_EXPIRED),
                store.eventKinds());
    }

    @Test
    void refusalsAndPlatformUseAreThrottledPerKey() {
        String revoked = store.add(KeyScope.CUSTOMER, null, Level.WRITE, clock.instant().plus(Duration.ofDays(1)),
                clock.instant(), List.of());
        for (int i = 0; i < 5; i++) {
            authenticate(revoked);
            authenticate(PLATFORM_KEY);
        }
        assertEquals(2, store.events.size());
        clock.advance(Duration.ofMinutes(1));
        authenticate(revoked);
        authenticate(PLATFORM_KEY);
        assertEquals(4, store.events.size());
    }

    @Test
    void lastUseIsWrittenAtMostOncePerResolution() {
        String key = store.add(KeyScope.CUSTOMER, null, Level.READ, clock.instant().plus(Duration.ofDays(1)), null,
                List.of());
        for (int i = 0; i < 10; i++) {
            authenticate(key);
        }
        assertEquals(1, store.touches.size());
        clock.advance(Duration.ofSeconds(59));
        authenticate(key);
        assertEquals(1, store.touches.size());
        clock.advance(Duration.ofSeconds(1));
        authenticate(key);
        assertEquals(2, store.touches.size());
    }

    @Test
    void aFailedEventWriteDoesNotChangeTheAnswer() {
        store.failEvents = true;
        assertTrue(authenticate(PLATFORM_KEY).isPresent());
    }

    private Optional<ApiPrincipal> authenticate(String key) {
        return authenticate(key, "10.1.1.1");
    }

    private Optional<ApiPrincipal> authenticate(String key, String remoteAddr) {
        return authenticator.authenticate(key, remoteAddr, REQUEST);
    }

    private static final class FakeStore implements ApiKeyStore {

        final Map<String, StoredKey> byHash = new HashMap<>();
        final List<String> lookups = new ArrayList<>();
        final List<UUID> touches = new ArrayList<>();
        final List<KeyEventRecord> events = new ArrayList<>();
        boolean failEvents;

        String add(KeyScope scope, UUID projectId, Level level, Instant expiresAt, Instant revokedAt,
                   List<String> cidrs) {
            return add(scope, projectId, level, expiresAt, revokedAt, OwnerState.LIVE, cidrs);
        }

        String add(KeyScope scope, UUID projectId, Level level, Instant expiresAt, Instant revokedAt,
                   OwnerState owner, List<String> cidrs) {
            String key = ApiKeys.generate();
            byHash.put(ApiKeys.sha256(key),
                    new StoredKey(UUID.randomUUID(), ACME, projectId, scope, level, expiresAt, revokedAt, owner,
                            cidrs));
            return key;
        }

        List<KeyEvent> eventKinds() {
            return events.stream().map(KeyEventRecord::event).toList();
        }

        @Override
        public Optional<StoredKey> findByHash(String sha256) {
            lookups.add(sha256);
            return Optional.ofNullable(byHash.get(sha256));
        }

        @Override
        public void touch(UUID keyId) {
            touches.add(keyId);
        }

        @Override
        public void recordEvent(KeyEventRecord event) {
            if (failEvents) {
                throw new IllegalStateException("database down");
            }
            events.add(event);
        }
    }

    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
