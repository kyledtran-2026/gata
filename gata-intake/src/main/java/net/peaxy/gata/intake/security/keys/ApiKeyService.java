package net.peaxy.gata.intake.security.keys;

import net.peaxy.gata.intake.security.AddressRange;
import net.peaxy.gata.intake.security.ApiKeyProperties;
import net.peaxy.gata.intake.security.ApiKeys;
import net.peaxy.gata.intake.security.ApiPrincipal;
import net.peaxy.gata.intake.security.KeyScope;
import net.peaxy.gata.intake.security.Level;
import net.peaxy.gata.intake.security.access.AccessException;
import net.peaxy.gata.intake.security.access.AccessGuard;
import net.peaxy.gata.intake.security.access.Owner;
import net.peaxy.gata.intake.security.access.ResourceType;
import net.peaxy.gata.intake.security.keys.ApiKeyAdminStore.AdminEvent;
import net.peaxy.gata.intake.security.keys.ApiKeyAdminStore.KeyDetails;
import net.peaxy.gata.intake.security.keys.ApiKeyAdminStore.KeyFilter;
import net.peaxy.gata.intake.security.keys.ApiKeyAdminStore.NewKey;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.ApiKeyView;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.CallerScope;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.CreateRequest;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.CreatedKey;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.KeyEventView;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.PlatformKeyView;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.RevokeRequest;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.UpdateRequest;
import net.peaxy.gata.intake.security.keys.ApiKeyApi.WhoAmI;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Customer and project key administration (docs/intake/key-management-plan.md,
 * "Key administration API").
 *
 * <p>The endpoint annotations already limit every operation to platform keys and customer keys of
 * the customer in the path (D4). This service adds what an annotation cannot see:
 * <ul>
 *     <li>a key never creates a stronger key: not a higher level, not a later expiry than its own (D5);</li>
 *     <li>expiry is required, defaulted and capped (D6);</li>
 *     <li>a key in the path belongs to the customer in the path, and a project to the key's customer,
 *         or the answer is 404 (D7).</li>
 * </ul>
 *
 * <p>The key text exists only in the create response: it is hashed here and the hash is stored.
 */
@Service
public class ApiKeyService {

    private static final Logger LOG = LoggerFactory.getLogger(ApiKeyService.class);

    static final int MAX_TITLE = 200;
    static final int MAX_DESCRIPTION = 2000;
    static final int MAX_CONTACT = 320;
    static final int MAX_NOTE = 2000;
    /** More ranges than this is a network description, not an allow list. */
    static final int MAX_CIDRS = 32;
    static final int MAX_EVENTS = 1000;

    private final ApiKeyAdminStore store;
    private final AccessGuard access;
    private final ApiKeyProperties props;
    private final Clock clock;

    /** The constructor Spring uses; {@code @Autowired} because a second one exists for tests. */
    @Autowired
    public ApiKeyService(ApiKeyAdminStore store, AccessGuard access, ApiKeyProperties props) {
        this(store, access, props, Clock.systemUTC());
    }

    /** For tests: a fixed clock makes expiry rules and states predictable. */
    ApiKeyService(ApiKeyAdminStore store, AccessGuard access, ApiKeyProperties props, Clock clock) {
        this.store = store;
        this.access = access;
        this.props = props;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- administration

    public CreatedKey create(UUID customerId, CreateRequest request, @Nullable String remoteAddr) {
        ApiPrincipal creator = access.caller();
        requireCreator(creator, customerId);
        KeyScope scope = required("scope", request.scope());
        Level level = required("level", request.level());
        if (!creator.level().covers(level)) {
            throw new AccessException.Forbidden("This key has " + creator.level()
                    + " access and cannot create a " + level + " key");
        }
        UUID projectId = projectOf(customerId, scope, request.projectId());
        Instant now = clock.instant();
        Instant expiresAt = expiry(creator, request.expiresAt(), now);
        KeyDetails details = details(request.title(), request.description(), request.ownerContact(),
                request.allowedCidrs());
        if (request.replacesKeyId() != null) {
            existing(customerId, request.replacesKeyId());
        }
        if (store.titleTaken(customerId, details.title(), null)) {
            throw new ApiKeyException.TitleTaken(details.title());
        }

        String key = ApiKeys.generate();
        NewKey newKey = new NewKey(customerId, projectId, scope, level, details, ApiKeys.sha256(key),
                ApiKeys.prefix(key), request.replacesKeyId(), creator.keyRef(), expiresAt);
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("scope", scope.name());
        facts.put("level", level.name());
        facts.put("expiresAt", expiresAt.toString());
        if (projectId != null) {
            facts.put("projectId", projectId.toString());
        }
        if (request.replacesKeyId() != null) {
            facts.put("replacesKeyId", request.replacesKeyId().toString());
        }
        ApiKeyRow row = store.create(newKey, new AdminEvent(creator.keyRef(), remoteAddr, facts));
        LOG.info("Created {} {} API key {} ({}) of customer {}, expiring {}, by {}", scope, level, row.id(),
                row.keyPrefix(), customerId, expiresAt, creator.keyRef());
        return new CreatedKey(key, ApiKeyView.of(row, now));
    }

    /**
     * @param expiringWithin ISO-8601 duration: keys that are not revoked and expire within it,
     *                       already expired ones included, so nothing about to break is missed
     */
    public List<ApiKeyView> list(UUID customerId, @Nullable UUID projectId, @Nullable KeyState state,
                                 @Nullable String expiringWithin) {
        if (projectId != null) {
            requireProjectOf(customerId, projectId, Level.READ);
        }
        Instant now = clock.instant();
        Instant expiringBefore = expiringWithin == null ? null : now.plus(positiveDuration("expiringWithin", expiringWithin));
        return store.list(customerId, new KeyFilter(projectId, state, now, expiringBefore)).stream()
                .map(row -> ApiKeyView.of(row, now))
                .toList();
    }

    public ApiKeyView get(UUID customerId, UUID keyId) {
        return ApiKeyView.of(existing(customerId, keyId), clock.instant());
    }

    /**
     * Changes the descriptive fields and the address list. A field left null keeps its value; a
     * request that changes nothing writes no event.
     */
    public ApiKeyView update(UUID customerId, UUID keyId, UpdateRequest request, @Nullable String remoteAddr) {
        ApiKeyRow row = existing(customerId, keyId);
        if (row.revoked()) {
            throw new ApiKeyException.Revoked(keyId);
        }
        KeyDetails next = details(
                request.title() == null ? row.title() : request.title(),
                request.description() == null ? row.description() : request.description(),
                request.ownerContact() == null ? row.ownerContact() : request.ownerContact(),
                request.allowedCidrs() == null ? row.allowedCidrs() : request.allowedCidrs());
        Map<String, String> changed = changes(row, next);
        if (changed.isEmpty()) {
            return ApiKeyView.of(row, clock.instant());
        }
        if (changed.containsKey("title") && store.titleTaken(customerId, next.title(), keyId)) {
            throw new ApiKeyException.TitleTaken(next.title());
        }
        ApiPrincipal actor = access.caller();
        ApiKeyRow updated = store.update(customerId, keyId, next, new AdminEvent(actor.keyRef(), remoteAddr, changed))
                .orElseThrow(() -> new ApiKeyException.Revoked(keyId)); // revoked between the read and the write
        LOG.info("Updated API key {} of customer {} ({}) by {}", keyId, customerId, changed.keySet(), actor.keyRef());
        return ApiKeyView.of(updated, clock.instant());
    }

    /**
     * Revokes the key at once: its next request gets 401. Revoking a revoked key changes nothing and
     * answers with the existing revocation, so a retried request is safe.
     */
    public ApiKeyView revoke(UUID customerId, UUID keyId, RevokeRequest request, @Nullable String remoteAddr) {
        RevokeReason reason = required("reason", request.reason());
        if (reason == RevokeReason.OWNER_DELETED) {
            throw new ApiKeyException.Invalid("reason OWNER_DELETED is set by deleting the customer or project; "
                    + "use COMPROMISED, ROTATED or NOT_NEEDED");
        }
        String note = optional("note", request.note(), MAX_NOTE);
        ApiKeyRow row = existing(customerId, keyId);
        if (row.revoked()) {
            return ApiKeyView.of(row, clock.instant());
        }
        ApiPrincipal actor = access.caller();
        ApiKeyRow revoked = store.revoke(customerId, keyId, reason, note,
                        new AdminEvent(actor.keyRef(), remoteAddr, Map.of("reason", reason.name())))
                .orElseGet(() -> existing(customerId, keyId)); // revoked by a concurrent request
        LOG.info("Revoked API key {} ({}) of customer {}: {} by {}", keyId, row.keyPrefix(), customerId, reason,
                actor.keyRef());
        return ApiKeyView.of(revoked, clock.instant());
    }

    public List<KeyEventView> events(UUID customerId, UUID keyId, int limit) {
        if (limit < 1 || limit > MAX_EVENTS) {
            throw new ApiKeyException.Invalid("limit must be between 1 and " + MAX_EVENTS);
        }
        existing(customerId, keyId);
        return store.events(keyId, limit).stream().map(KeyEventView::of).toList();
    }

    // ---------------------------------------------------------------- the caller and platform keys

    public WhoAmI whoami() {
        ApiPrincipal who = access.caller();
        Instant expiresAt = who.expiresAt();
        boolean soon = expiresAt != null
                && expiresAt.isBefore(clock.instant().plus(props.keys().expiryWarning()));
        return switch (who) {
            case ApiPrincipal.Platform p ->
                    new WhoAmI(CallerScope.PLATFORM, p.level(), p.keyRef(), null, null, null, null, null, false);
            case ApiPrincipal.Customer c -> stored(CallerScope.CUSTOMER, c.keyId(), c, c.customerId(), null, soon);
            case ApiPrincipal.Project p -> stored(CallerScope.PROJECT, p.keyId(), p, p.customerId(), p.projectId(), soon);
        };
    }

    /** The configured keys in configuration order, never the keys themselves. */
    public List<PlatformKeyView> platformKeys() {
        Map<String, Instant> lastUsed = store.platformLastUsed();
        String callerRef = access.caller().keyRef();
        return props.configuredKeys().stream()
                .map(k -> new PlatformKeyView(k.ref(), k.hashed() ? "sha256" : "plain",
                        HexFormat.of().formatHex(k.sha256()).substring(0, 12), lastUsed.get(k.ref()),
                        k.ref().equals(callerRef)))
                .toList();
    }

    // ---------------------------------------------------------------- rules

    /**
     * Platform keys and customer keys of this customer. The endpoint's annotation enforces this
     * already; repeating it here keeps the rule true for any future caller of the service.
     */
    private static void requireCreator(ApiPrincipal creator, UUID customerId) {
        switch (creator) {
            case ApiPrincipal.Platform p -> {
            }
            case ApiPrincipal.Customer c -> {
                if (!c.customerId().equals(customerId)) {
                    throw new AccessException.NotFound(ResourceType.CUSTOMER, customerId);
                }
            }
            case ApiPrincipal.Project p ->
                    throw new AccessException.Forbidden("Keys are created with a customer key; project keys cannot create keys");
        }
    }

    /** The project of a PROJECT key, which must be an active project of the customer; none for a CUSTOMER key. */
    private @Nullable UUID projectOf(UUID customerId, KeyScope scope, @Nullable UUID projectId) {
        return switch (scope) {
            case CUSTOMER -> {
                if (projectId != null) {
                    throw new ApiKeyException.Invalid("A CUSTOMER key reaches every project of the customer; leave projectId out");
                }
                yield null;
            }
            case PROJECT -> {
                if (projectId == null) {
                    throw new ApiKeyException.Invalid("projectId is required for a PROJECT key");
                }
                requireProjectOf(customerId, projectId, Level.WRITE);
                yield projectId;
            }
        };
    }

    /** 404 for a project outside the caller's reach, and for a project of another customer than the path's. */
    private void requireProjectOf(UUID customerId, UUID projectId, Level level) {
        Owner.OfProject project = access.requireProject(projectId, level);
        if (!project.customerId().equals(customerId)) {
            throw new AccessException.NotFound(ResourceType.PROJECT, projectId);
        }
    }

    /**
     * D5 and D6. An explicit expiry later than the creator's own is refused (403), because the caller
     * asked for something its key may not grant; the default is cut to the creator's expiry instead,
     * because the caller asked for nothing in particular. Whole seconds, so the stored value and the
     * response are the same.
     */
    private Instant expiry(ApiPrincipal creator, @Nullable Instant requested, Instant now) {
        ApiKeyProperties.Keys settings = props.keys();
        Instant ceiling = creator.expiresAt();
        Instant expiresAt;
        if (requested == null) {
            expiresAt = now.plus(settings.defaultLifetime());
            if (ceiling != null && expiresAt.isAfter(ceiling)) {
                expiresAt = ceiling;
            }
        } else {
            Instant latest = now.plus(settings.maxLifetime());
            if (requested.isAfter(latest)) {
                throw new ApiKeyException.Invalid("expiresAt may be at most " + settings.maxLifetime()
                        + " ahead, so no later than " + latest.truncatedTo(ChronoUnit.SECONDS));
            }
            if (ceiling != null && requested.isAfter(ceiling)) {
                throw new AccessException.Forbidden("A key cannot outlive the key that creates it; this key expires at "
                        + ceiling);
            }
            expiresAt = requested;
        }
        expiresAt = expiresAt.truncatedTo(ChronoUnit.SECONDS);
        if (!expiresAt.isAfter(now)) {
            throw new ApiKeyException.Invalid("expiresAt must be in the future");
        }
        return expiresAt;
    }

    /** Validated and normalized: stripped text, empty description as none, ranges in canonical form without duplicates. */
    static KeyDetails details(@Nullable String title, @Nullable String description, @Nullable String ownerContact,
                              @Nullable List<String> allowedCidrs) {
        List<String> cidrs = allowedCidrs == null ? List.of() : allowedCidrs;
        if (cidrs.size() > MAX_CIDRS) {
            throw new ApiKeyException.Invalid("allowedCidrs may hold at most " + MAX_CIDRS + " ranges");
        }
        Set<String> ranges = new LinkedHashSet<>();
        for (String cidr : cidrs) {
            try {
                ranges.add(AddressRange.parse(cidr).cidr());
            } catch (IllegalArgumentException e) {
                throw new ApiKeyException.Invalid("allowedCidrs: " + e.getMessage());
            }
        }
        return new KeyDetails(requiredText("title", title, MAX_TITLE), optional("description", description, MAX_DESCRIPTION),
                requiredText("ownerContact", ownerContact, MAX_CONTACT), List.copyOf(ranges));
    }

    /**
     * The changed fields, as the UPDATED event records them: the name of every changed field, and the
     * new address list, because it changes where the key works. Stored ranges are compared in
     * canonical form, since Postgres prints IPv6 ranges shorter than {@link AddressRange#cidr()}.
     */
    private static Map<String, String> changes(ApiKeyRow row, KeyDetails next) {
        Map<String, String> changed = new LinkedHashMap<>();
        if (!row.title().equals(next.title())) {
            changed.put("title", "changed");
        }
        if (!Objects.equals(row.description(), next.description())) {
            changed.put("description", "changed");
        }
        if (!row.ownerContact().equals(next.ownerContact())) {
            changed.put("ownerContact", "changed");
        }
        List<String> current = new ArrayList<>();
        for (String cidr : row.allowedCidrs()) {
            current.add(AddressRange.parse(cidr).cidr());
        }
        if (!current.equals(next.allowedCidrs())) {
            changed.put("allowedCidrs", String.join(",", next.allowedCidrs()));
        }
        return changed;
    }

    private ApiKeyRow existing(UUID customerId, UUID keyId) {
        return store.find(customerId, keyId)
                .orElseThrow(() -> new AccessException.NotFound(ResourceType.API_KEY, keyId));
    }

    private WhoAmI stored(CallerScope scope, UUID keyId, ApiPrincipal who, UUID customerId, @Nullable UUID projectId,
                          boolean soon) {
        // The row can only be missing if the key was deleted with its customer during this request.
        var row = store.find(keyId);
        return new WhoAmI(scope, who.level(), who.keyRef(), customerId, projectId,
                row.map(ApiKeyRow::title).orElse(null), row.map(ApiKeyRow::keyPrefix).orElse(null),
                who.expiresAt(), soon);
    }

    private static <T> T required(String field, @Nullable T value) {
        if (value == null) {
            throw new ApiKeyException.Invalid(field + " is required");
        }
        return value;
    }

    private static String requiredText(String field, @Nullable String value, int max) {
        String text = optional(field, value, max);
        if (text == null) {
            throw new ApiKeyException.Invalid(field + " is required");
        }
        return text;
    }

    /** Stripped; blank is none. */
    private static @Nullable String optional(String field, @Nullable String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.strip();
        if (text.length() > max) {
            throw new ApiKeyException.Invalid(field + " may be at most " + max + " characters");
        }
        return text;
    }

    private static Duration positiveDuration(String field, String text) {
        try {
            Duration duration = Duration.parse(text.strip().toUpperCase(Locale.ROOT));
            if (duration.isNegative() || duration.isZero()) {
                throw new ApiKeyException.Invalid(field + " must be a positive duration");
            }
            return duration;
        } catch (DateTimeParseException e) {
            throw new ApiKeyException.Invalid(field + " must be an ISO-8601 duration such as P14D, not " + text);
        }
    }
}
