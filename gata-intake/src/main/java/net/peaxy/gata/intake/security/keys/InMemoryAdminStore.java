package net.peaxy.gata.intake.security.keys;

import net.peaxy.gata.intake.security.KeyEvent;
import org.jspecify.annotations.Nullable;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * {@link ApiKeyAdminStore} in memory, with the database rules the service relies on: titles of keys
 * that are not revoked are unique per customer (case-insensitive), and update and revoke match only
 * keys that are not revoked. Records the events a change writes, and the hashes, so tests can see
 * that the key text never reaches the store.
 */
final class InMemoryAdminStore implements ApiKeyAdminStore {

    private final Clock clock;
    final Map<UUID, ApiKeyRow> keys = new LinkedHashMap<>();
    final Map<UUID, String> hashes = new HashMap<>();
    final List<Recorded> events = new ArrayList<>();
    final Map<String, Instant> platformUses = new HashMap<>();

    record Recorded(UUID keyId, KeyEvent event, AdminEvent admin) {
    }

    InMemoryAdminStore(Clock clock) {
        this.clock = clock;
    }

    /** A key put straight into the store, as earlier requests would have created it. */
    ApiKeyRow seed(ApiKeyRow row) {
        keys.put(row.id(), row);
        return row;
    }

    @Override
    public ApiKeyRow create(NewKey key, AdminEvent event) {
        if (titleTaken(key.customerId(), key.details().title(), null)) {
            throw new ApiKeyException.TitleTaken(key.details().title());
        }
        ApiKeyRow row = new ApiKeyRow(UUID.randomUUID(), key.customerId(), key.projectId(), key.scope(), key.level(),
                key.details().title(), key.details().description(), key.details().ownerContact(), key.keyPrefix(),
                key.details().allowedCidrs(), key.replacesKeyId(), clock.instant(), key.createdBy(), key.expiresAt(),
                null, null, null, null, null, false);
        keys.put(row.id(), row);
        hashes.put(row.id(), key.keySha256());
        events.add(new Recorded(row.id(), KeyEvent.CREATED, event));
        return row;
    }

    @Override
    public Optional<ApiKeyRow> find(UUID customerId, UUID keyId) {
        return find(keyId).filter(k -> k.customerId().equals(customerId));
    }

    @Override
    public Optional<ApiKeyRow> find(UUID keyId) {
        return Optional.ofNullable(keys.get(keyId));
    }

    @Override
    public List<ApiKeyRow> list(UUID customerId, KeyFilter filter) {
        return keys.values().stream()
                .filter(k -> k.customerId().equals(customerId))
                .filter(k -> filter.projectId() == null || filter.projectId().equals(k.projectId()))
                .filter(k -> filter.state() == null || k.state(filter.now()) == filter.state())
                .filter(k -> filter.expiringBefore() == null
                        || (!k.revoked() && k.expiresAt().isBefore(filter.expiringBefore())))
                .sorted(Comparator.comparing(ApiKeyRow::created).reversed())
                .toList();
    }

    @Override
    public boolean titleTaken(UUID customerId, String title, @Nullable UUID except) {
        String lower = title.toLowerCase(Locale.ROOT);
        return keys.values().stream().anyMatch(k -> k.customerId().equals(customerId) && !k.revoked()
                && k.title().toLowerCase(Locale.ROOT).equals(lower) && !k.id().equals(except));
    }

    @Override
    public Optional<ApiKeyRow> update(UUID customerId, UUID keyId, KeyDetails d, AdminEvent event) {
        Optional<ApiKeyRow> current = find(customerId, keyId).filter(k -> !k.revoked());
        if (current.isEmpty()) {
            return Optional.empty();
        }
        if (titleTaken(customerId, d.title(), keyId)) {
            throw new ApiKeyException.TitleTaken(d.title());
        }
        ApiKeyRow k = current.get();
        ApiKeyRow updated = new ApiKeyRow(k.id(), k.customerId(), k.projectId(), k.scope(), k.level(), d.title(),
                d.description(), d.ownerContact(), k.keyPrefix(), d.allowedCidrs(), k.replacesKeyId(), k.created(),
                k.createdBy(), k.expiresAt(), k.lastUsedAt(), null, null, null, null, k.ownerDisabled());
        keys.put(keyId, updated);
        events.add(new Recorded(keyId, KeyEvent.UPDATED, event));
        return Optional.of(updated);
    }

    @Override
    public Optional<ApiKeyRow> revoke(UUID customerId, UUID keyId, RevokeReason reason, @Nullable String note,
                                      AdminEvent event) {
        Optional<ApiKeyRow> current = find(customerId, keyId).filter(k -> !k.revoked());
        if (current.isEmpty()) {
            return Optional.empty();
        }
        ApiKeyRow k = current.get();
        ApiKeyRow revoked = new ApiKeyRow(k.id(), k.customerId(), k.projectId(), k.scope(), k.level(), k.title(),
                k.description(), k.ownerContact(), k.keyPrefix(), k.allowedCidrs(), k.replacesKeyId(), k.created(),
                k.createdBy(), k.expiresAt(), k.lastUsedAt(), clock.instant(), event.actor(), reason, note,
                k.ownerDisabled());
        keys.put(keyId, revoked);
        events.add(new Recorded(keyId, KeyEvent.REVOKED, event));
        return Optional.of(revoked);
    }

    @Override
    public int revokeOwned(UUID customerId, @Nullable UUID projectId, AdminEvent event) {
        List<UUID> live = keys.values().stream()
                .filter(k -> k.customerId().equals(customerId) && !k.revoked())
                .filter(k -> projectId == null || projectId.equals(k.projectId()))
                .map(ApiKeyRow::id)
                .toList();
        live.forEach(id -> revoke(customerId, id, RevokeReason.OWNER_DELETED, null, event));
        return live.size();
    }

    @Override
    public List<KeyEventRow> events(UUID keyId, int limit) {
        List<KeyEventRow> rows = new ArrayList<>();
        for (int i = events.size() - 1; i >= 0 && rows.size() < limit; i--) {
            Recorded e = events.get(i);
            if (e.keyId().equals(keyId)) {
                rows.add(new KeyEventRow(UUID.randomUUID(), e.event(), e.admin().actor(), e.admin().remoteAddr(),
                        e.admin().details(), clock.instant()));
            }
        }
        return rows;
    }

    @Override
    public Map<String, Instant> platformLastUsed() {
        return Map.copyOf(platformUses);
    }

    List<Recorded> eventsOf(UUID keyId) {
        return events.stream().filter(e -> e.keyId().equals(keyId)).toList();
    }
}
