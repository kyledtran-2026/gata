package net.peaxy.gata.intake.security.keys;

import net.peaxy.gata.intake.security.ApiKeyProperties;
import net.peaxy.gata.intake.security.ApiKeys;
import net.peaxy.gata.intake.security.ApiPrincipal;
import net.peaxy.gata.intake.security.CurrentCaller;
import net.peaxy.gata.intake.security.KeyEvent;
import net.peaxy.gata.intake.security.KeyScope;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.AccessException;
import net.peaxy.gata.intake.security.access.AccessGuard;
import net.peaxy.gata.intake.security.access.Owner;
import net.peaxy.gata.intake.security.access.ResourceType;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.ApiKeyView;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.CallerScope;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.CreateRequest;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.CreatedKey;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.PlatformKeyView;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.RevokeRequest;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.UpdateRequest;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.WhoAmI;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The administration rules (D4–D7) against an in-memory store; the SQL is checked against Postgres. */
class ApiKeyServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-15T12:00:00Z");
    private static final UUID ACME = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID MANUALS = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID FOREIGN = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final String ADDR = "198.51.100.7";
    private static final String HASHED_ENTRY = "sha256:" + "ab".repeat(32);

    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final InMemoryAdminStore store = new InMemoryAdminStore(clock);
    private ApiPrincipal caller = new ApiPrincipal.Platform("config[0]");
    private final ApiKeyService service = new ApiKeyService(store, guard(),
            new ApiKeyProperties(List.of("plain-platform-key", HASHED_ENTRY), ApiKeyProperties.Keys.defaults()), clock);

    // ---------------------------------------------------------------- create

    @Test
    void aPlatformKeyCreatesAProjectKeyAndOnlyTheHashIsStored() {
        CreatedKey created = service.create(ACME, request("Nightly sync", KeyScope.PROJECT, MANUALS, Level.READ, null), ADDR);

        assertTrue(ApiKeys.looksLikeKey(created.key()));
        ApiKeyView view = created.apiKey();
        assertEquals(ApiKeys.prefix(created.key()), view.keyPrefix());
        assertEquals(ApiKeys.sha256(created.key()), store.hashes.get(view.id()));
        assertNotEquals(created.key(), store.hashes.get(view.id()));
        assertFalse(created.toString().contains(created.key()), "the key never appears in toString");
        assertEquals(KeyState.ACTIVE, view.state());
        assertEquals(MANUALS, view.projectId());
        assertEquals("config[0]", view.createdBy());
        assertEquals(NOW.plus(Duration.ofDays(90)), view.expiresAt(), "default lifetime");

        InMemoryAdminStore.Recorded event = store.eventsOf(view.id()).getFirst();
        assertEquals(KeyEvent.CREATED, event.event());
        assertEquals("config[0]", event.admin().actor());
        assertEquals(ADDR, event.admin().remoteAddr());
        assertEquals(Map.of("scope", "PROJECT", "level", "READ", "projectId", MANUALS.toString(),
                "expiresAt", view.expiresAt().toString()), event.admin().details());
    }

    @Test
    void theDefaultExpiryIsCutToTheCreatorsOwn() {
        caller = customerKey(Level.WRITE, NOW.plus(Duration.ofDays(30)));

        ApiKeyView view = service.create(ACME, request("CI", KeyScope.CUSTOMER, null, Level.WRITE, null), ADDR).apiKey();

        assertEquals(NOW.plus(Duration.ofDays(30)), view.expiresAt());
    }

    @Test
    void anExplicitExpiryIsCheckedAndKeptToWholeSeconds() {
        Instant asked = NOW.plus(Duration.ofDays(10)).plusMillis(750);
        assertEquals(NOW.plus(Duration.ofDays(10)),
                service.create(ACME, request("A", KeyScope.CUSTOMER, null, Level.READ, asked), ADDR).apiKey().expiresAt());

        assertThrows(ApiKeyException.Invalid.class,
                () -> service.create(ACME, request("B", KeyScope.CUSTOMER, null, Level.READ, NOW.minusSeconds(1)), ADDR));
        assertThrows(ApiKeyException.Invalid.class,
                () -> service.create(ACME, request("C", KeyScope.CUSTOMER, null, Level.READ, NOW.plusMillis(400)), ADDR),
                "under a second ahead is now once cut to seconds");
        assertThrows(ApiKeyException.Invalid.class, () -> service.create(ACME,
                request("D", KeyScope.CUSTOMER, null, Level.READ, NOW.plus(Duration.ofDays(366))), ADDR), "max lifetime");
    }

    @Test
    void aKeyNeverCreatesAStrongerKey() {
        caller = customerKey(Level.WRITE, NOW.plus(Duration.ofDays(30)));
        AccessException.Forbidden outlives = assertThrows(AccessException.Forbidden.class, () -> service.create(ACME,
                request("Later", KeyScope.CUSTOMER, null, Level.READ, NOW.plus(Duration.ofDays(31))), ADDR));
        assertTrue(outlives.getMessage().contains("outlive"));

        caller = customerKey(Level.READ, NOW.plus(Duration.ofDays(30)));
        assertThrows(AccessException.Forbidden.class,
                () -> service.create(ACME, request("Writer", KeyScope.PROJECT, MANUALS, Level.WRITE, null), ADDR));
        assertTrue(store.keys.isEmpty());
    }

    @Test
    void projectKeysCreateNoKeysAndCustomerKeysOnlyTheirOwnCustomers() {
        caller = new ApiPrincipal.Project(UUID.randomUUID(), ACME, MANUALS, Level.WRITE, NOW.plus(Duration.ofDays(30)));
        assertThrows(AccessException.Forbidden.class,
                () -> service.create(ACME, request("P", KeyScope.PROJECT, MANUALS, Level.READ, null), ADDR));

        caller = customerKey(Level.WRITE, NOW.plus(Duration.ofDays(30)));
        assertThrows(AccessException.NotFound.class,
                () -> service.create(OTHER, request("X", KeyScope.CUSTOMER, null, Level.READ, null), ADDR));
    }

    @Test
    void aProjectOfAnotherCustomerIsNotFound() {
        assertThrows(AccessException.NotFound.class,
                () -> service.create(ACME, request("F", KeyScope.PROJECT, FOREIGN, Level.READ, null), ADDR),
                "even for a platform key, the project must be the path customer's");
        caller = customerKey(Level.WRITE, NOW.plus(Duration.ofDays(30)));
        assertThrows(AccessException.NotFound.class,
                () -> service.create(ACME, request("F", KeyScope.PROJECT, FOREIGN, Level.READ, null), ADDR));
    }

    @Test
    void missingAndContradictoryFieldsAreBadRequests() {
        assertInvalid("scope is required", new CreateRequest("T", null, "ops@acme", null, null, Level.READ, null, null, null));
        assertInvalid("level is required", new CreateRequest("T", null, "ops@acme", KeyScope.CUSTOMER, null, null, null, null, null));
        assertInvalid("title is required", new CreateRequest("  ", null, "ops@acme", KeyScope.CUSTOMER, null, Level.READ, null, null, null));
        assertInvalid("ownerContact is required", new CreateRequest("T", null, null, KeyScope.CUSTOMER, null, Level.READ, null, null, null));
        assertInvalid("leave projectId out", request("T", KeyScope.CUSTOMER, MANUALS, Level.READ, null));
        assertInvalid("projectId is required", request("T", KeyScope.PROJECT, null, Level.READ, null));
        assertInvalid("at most 200", new CreateRequest("x".repeat(201), null, "ops@acme", KeyScope.CUSTOMER, null, Level.READ, null, null, null));
    }

    @Test
    void titlesAreUniqueAmongKeysThatAreNotRevoked() {
        ApiKeyView first = service.create(ACME, request("CI pipeline", KeyScope.CUSTOMER, null, Level.READ, null), ADDR).apiKey();
        assertThrows(ApiKeyException.TitleTaken.class,
                () -> service.create(ACME, request("ci PIPELINE", KeyScope.CUSTOMER, null, Level.READ, null), ADDR));
        service.create(OTHER, request("CI pipeline", KeyScope.CUSTOMER, null, Level.READ, null), ADDR);

        service.revoke(ACME, first.id(), new RevokeRequest(RevokeReason.ROTATED, null), ADDR);
        ApiKeyView second = service.create(ACME,
                new CreateRequest("CI pipeline", null, "ops@acme", KeyScope.CUSTOMER, null, Level.READ, null, null, first.id()),
                ADDR).apiKey();
        assertEquals(first.id(), second.replacesKeyId());
    }

    @Test
    void addressRangesAreStoredInCanonicalFormWithoutDuplicates() {
        CreateRequest ranges = new CreateRequest("Office", null, "ops@acme", KeyScope.CUSTOMER, null, Level.READ, null,
                List.of("10.1.2.3/8", "10.0.0.0/8", "192.0.2.7"), null);
        assertEquals(List.of("10.0.0.0/8", "192.0.2.7/32"), service.create(ACME, ranges, ADDR).apiKey().allowedCidrs());

        assertInvalid("allowedCidrs", new CreateRequest("Bad", null, "ops@acme", KeyScope.CUSTOMER, null, Level.READ,
                null, List.of("intranet.local/24"), null));
    }

    @Test
    void aReplacedKeyMustBeTheCustomers() {
        ApiKeyRow foreign = store.seed(row(OTHER, "Theirs", NOW.plus(Duration.ofDays(5)), null));
        assertThrows(AccessException.NotFound.class, () -> service.create(ACME,
                new CreateRequest("Mine", null, "ops@acme", KeyScope.CUSTOMER, null, Level.READ, null, null, foreign.id()),
                ADDR));
    }

    // ---------------------------------------------------------------- update and revoke

    @Test
    void anUpdateKeepsNullFieldsAndRecordsWhatChanged() {
        ApiKeyView key = service.create(ACME, new CreateRequest("CI", "builds", "ops@acme", KeyScope.CUSTOMER, null,
                Level.READ, null, List.of("10.0.0.0/8"), null), ADDR).apiKey();

        ApiKeyView updated = service.update(ACME, key.id(), new UpdateRequest("CI builds", "", null, null), ADDR);

        assertEquals("CI builds", updated.title());
        assertNull(updated.description(), "an empty description clears it");
        assertEquals("ops@acme", updated.ownerContact());
        assertEquals(List.of("10.0.0.0/8"), updated.allowedCidrs());
        InMemoryAdminStore.Recorded event = store.eventsOf(key.id()).getLast();
        assertEquals(KeyEvent.UPDATED, event.event());
        assertEquals(Map.of("title", "changed", "description", "changed"), event.admin().details());

        int events = store.events.size();
        service.update(ACME, key.id(), new UpdateRequest("CI builds", null, null, List.of("10.9.9.9/8")), ADDR);
        assertEquals(events, store.events.size(), "nothing changed, nothing recorded");

        service.update(ACME, key.id(), new UpdateRequest(null, null, null, List.of()), ADDR);
        assertEquals(Map.of("allowedCidrs", ""), store.eventsOf(key.id()).getLast().admin().details(),
                "an empty list allows any address, and the event says so");
    }

    @Test
    void aRevokedKeyCannotBeChangedAndAnotherKeysTitleCannotBeTaken() {
        ApiKeyView a = service.create(ACME, request("A", KeyScope.CUSTOMER, null, Level.READ, null), ADDR).apiKey();
        ApiKeyView b = service.create(ACME, request("B", KeyScope.CUSTOMER, null, Level.READ, null), ADDR).apiKey();
        assertThrows(ApiKeyException.TitleTaken.class,
                () -> service.update(ACME, b.id(), new UpdateRequest("a", null, null, null), ADDR));

        service.revoke(ACME, a.id(), new RevokeRequest(RevokeReason.NOT_NEEDED, null), ADDR);
        assertThrows(ApiKeyException.Revoked.class,
                () -> service.update(ACME, a.id(), new UpdateRequest("A2", null, null, null), ADDR));
    }

    @Test
    void revokingTwiceKeepsTheFirstRevocation() {
        caller = customerKey(Level.WRITE, NOW.plus(Duration.ofDays(30)));
        ApiKeyView key = service.create(ACME, request("Leaky", KeyScope.CUSTOMER, null, Level.READ, null), ADDR).apiKey();

        ApiKeyView first = service.revoke(ACME, key.id(), new RevokeRequest(RevokeReason.COMPROMISED, "pasted in a ticket"), ADDR);
        ApiKeyView again = service.revoke(ACME, key.id(), new RevokeRequest(RevokeReason.NOT_NEEDED, null), ADDR);

        assertEquals(KeyState.REVOKED, first.state());
        assertEquals(caller.keyRef(), first.revokedBy());
        assertEquals(RevokeReason.COMPROMISED, again.revokeReason());
        assertEquals("pasted in a ticket", again.revokeNote());
        assertEquals(1, store.eventsOf(key.id()).stream().filter(e -> e.event() == KeyEvent.REVOKED).count());
        assertInvalidThrows("reason is required",
                () -> service.revoke(ACME, key.id(), new RevokeRequest(null, null), ADDR));
    }

    @Test
    void ownerDeletedIsNotAReasonARequestCanGive() {
        ApiKeyView key = service.create(ACME, request("CI", KeyScope.CUSTOMER, null, Level.READ, null), ADDR).apiKey();

        assertInvalidThrows("OWNER_DELETED",
                () -> service.revoke(ACME, key.id(), new RevokeRequest(RevokeReason.OWNER_DELETED, null), ADDR));
        assertEquals(KeyState.ACTIVE, service.get(ACME, key.id()).state());
    }

    @Test
    void aKeyThroughAnotherCustomersPathIsNotFound() {
        ApiKeyRow theirs = store.seed(row(OTHER, "Theirs", NOW.plus(Duration.ofDays(5)), null));

        AccessException.NotFound e = assertThrows(AccessException.NotFound.class, () -> service.get(ACME, theirs.id()));
        assertEquals("API key " + theirs.id() + " not found", e.getMessage());
        assertThrows(AccessException.NotFound.class, () -> service.events(ACME, theirs.id(), 10));
        assertThrows(AccessException.NotFound.class,
                () -> service.revoke(ACME, theirs.id(), new RevokeRequest(RevokeReason.COMPROMISED, null), ADDR));
        assertNull(store.keys.get(theirs.id()).revokedAt());
    }

    // ---------------------------------------------------------------- list, events

    @Test
    void theListFiltersByStateAndUpcomingExpiry() {
        ApiKeyRow soon = store.seed(row(ACME, "Soon", NOW.plus(Duration.ofDays(3)), null));
        ApiKeyRow later = store.seed(row(ACME, "Later", NOW.plus(Duration.ofDays(60)), null));
        ApiKeyRow expired = store.seed(row(ACME, "Expired", NOW.minus(Duration.ofDays(1)), null));
        ApiKeyRow revoked = store.seed(row(ACME, "Revoked", NOW.plus(Duration.ofDays(3)), NOW.minus(Duration.ofHours(1))));
        store.seed(row(OTHER, "Theirs", NOW.plus(Duration.ofDays(3)), null));

        assertEquals(4, service.list(ACME, null, null, null).size());
        assertEquals(List.of(soon.id(), later.id()).stream().sorted().toList(),
                service.list(ACME, null, KeyState.ACTIVE, null).stream().map(ApiKeyView::id).sorted().toList());
        assertEquals(List.of(expired.id()), ids(service.list(ACME, null, KeyState.EXPIRED, null)));
        assertEquals(List.of(revoked.id()), ids(service.list(ACME, null, KeyState.REVOKED, null)));
        assertEquals(List.of(expired.id(), soon.id()).stream().sorted().toList(),
                service.list(ACME, null, null, "p14d").stream().map(ApiKeyView::id).sorted().toList(),
                "expiring soon includes the expired, never the revoked");

        assertInvalidThrows("ISO-8601", () -> service.list(ACME, null, null, "two weeks"));
        assertInvalidThrows("positive", () -> service.list(ACME, null, null, "PT0S"));
        assertThrows(AccessException.NotFound.class, () -> service.list(ACME, FOREIGN, null, null));
    }

    @Test
    void eventsAreNewestFirstWithinALimit() {
        ApiKeyView key = service.create(ACME, request("E", KeyScope.CUSTOMER, null, Level.READ, null), ADDR).apiKey();
        service.update(ACME, key.id(), new UpdateRequest("E2", null, null, null), ADDR);

        assertEquals(List.of(KeyEvent.UPDATED, KeyEvent.CREATED),
                service.events(ACME, key.id(), 10).stream().map(ApiKeyApi.KeyEventView::event).toList());
        assertInvalidThrows("limit", () -> service.events(ACME, key.id(), 0));
        assertInvalidThrows("limit", () -> service.events(ACME, key.id(), ApiKeyService.MAX_EVENTS + 1));
    }

    // ---------------------------------------------------------------- whoami, platform keys

    @Test
    void whoamiDescribesTheCaller() {
        WhoAmI platform = service.whoami();
        assertEquals(CallerScope.PLATFORM, platform.scope());
        assertEquals("config[0]", platform.keyRef());
        assertNull(platform.expiresAt());

        ApiKeyRow mine = store.seed(row(ACME, "Dashboard", NOW.plus(Duration.ofDays(10)), null));
        caller = new ApiPrincipal.Customer(mine.id(), ACME, Level.READ, mine.expiresAt());
        WhoAmI customer = service.whoami();
        assertEquals(CallerScope.CUSTOMER, customer.scope());
        assertEquals("Dashboard", customer.title());
        assertEquals(mine.keyPrefix(), customer.keyPrefix());
        assertTrue(customer.expiresSoon(), "10 days is within the 14-day warning");
    }

    @Test
    void platformKeysAreListedByReferenceNeverByKey() {
        store.platformUses.put("config[1]", NOW.minus(Duration.ofHours(2)));
        caller = new ApiPrincipal.Platform("config[1]");

        List<PlatformKeyView> keys = service.platformKeys();

        assertEquals(List.of("config[0]", "config[1]"), keys.stream().map(PlatformKeyView::ref).toList());
        assertEquals("plain", keys.get(0).form());
        assertEquals("sha256", keys.get(1).form());
        assertEquals("abababababab", keys.get(1).hashPrefix());
        assertNull(keys.get(0).lastUsedAt());
        assertEquals(NOW.minus(Duration.ofHours(2)), keys.get(1).lastUsedAt());
        assertFalse(keys.get(0).caller());
        assertTrue(keys.get(1).caller());
        assertFalse(keys.toString().contains("plain-platform-key"));
    }

    // ---------------------------------------------------------------- fixtures

    private AccessGuard guard() {
        CurrentCaller current = new CurrentCaller() {
            @Override
            public ApiPrincipal get() {
                return caller;
            }
        };
        return new AccessGuard(current, (type, id) -> {
            if (type == ResourceType.CUSTOMER && (id.equals(ACME) || id.equals(OTHER))) {
                return Optional.of(new Owner.OfCustomer(id));
            }
            if (type == ResourceType.PROJECT && id.equals(MANUALS)) {
                return Optional.of(new Owner.OfProject(ACME, MANUALS));
            }
            if (type == ResourceType.PROJECT && id.equals(FOREIGN)) {
                return Optional.of(new Owner.OfProject(OTHER, FOREIGN));
            }
            return Optional.empty();
        });
    }

    private static ApiPrincipal customerKey(Level level, Instant expiresAt) {
        return new ApiPrincipal.Customer(UUID.randomUUID(), ACME, level, expiresAt);
    }

    private static CreateRequest request(String title, KeyScope scope, @Nullable UUID projectId, Level level,
                                         @Nullable Instant expiresAt) {
        return new CreateRequest(title, null, "ops@acme.example", scope, projectId, level, expiresAt, null, null);
    }

    private static ApiKeyRow row(UUID customerId, String title, Instant expiresAt, @Nullable Instant revokedAt) {
        return new ApiKeyRow(UUID.randomUUID(), customerId, null, KeyScope.CUSTOMER, Level.READ, title, null,
                "ops@example", "gak_" + title.toLowerCase().replace(' ', '_').substring(0, Math.min(8, title.length())),
                List.of(), null, NOW.minus(Duration.ofDays(30)), "config[0]", expiresAt, null, revokedAt,
                revokedAt == null ? null : "config[0]", revokedAt == null ? null : RevokeReason.NOT_NEEDED, null,
                false);
    }

    private static List<UUID> ids(List<ApiKeyView> views) {
        return views.stream().map(ApiKeyView::id).toList();
    }

    private void assertInvalid(String expected, CreateRequest request) {
        assertInvalidThrows(expected, () -> service.create(ACME, request, ADDR));
    }

    private static void assertInvalidThrows(String expected, Runnable call) {
        ApiKeyException.Invalid e = assertThrows(ApiKeyException.Invalid.class, call::run);
        assertTrue(e.getMessage().contains(expected), () -> "'" + e.getMessage() + "' should mention '" + expected + "'");
    }
}
