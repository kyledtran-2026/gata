package net.peaxy.gata.intake.security.keys;

import net.peaxy.gata.intake.security.KeyEvent;
import net.peaxy.gata.intake.security.KeyScope;
import net.peaxy.gata.intake.security.Level;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * What key administration reads and writes. {@link ApiKeyAdminRepository} implements it; the
 * service depends on this interface alone, so its rules are unit-tested against an in-memory store.
 *
 * <p>Every change writes its event together with the change, in one statement: a key never exists
 * without its CREATED event, and an event never describes a change that was rolled back.
 *
 * <p>Keys whose customer or project is soft deleted are left out of every read, as the owner is.
 * They were revoked with it ({@link #revokeOwned}); they and their events stay in the tables until
 * the owner is purged.
 */
public interface ApiKeyAdminStore {

    /**
     * Stores a new key and its CREATED event.
     *
     * @throws ApiKeyException.TitleTaken when another key of the customer that is not revoked has the title
     */
    ApiKeyRow create(NewKey key, AdminEvent event);

    /** The customer's key, in any state. */
    Optional<ApiKeyRow> find(UUID customerId, UUID keyId);

    /** A key by id alone, for whoami: the caller's own key. */
    Optional<ApiKeyRow> find(UUID keyId);

    /** The customer's keys matching the filter, newest first. */
    List<ApiKeyRow> list(UUID customerId, KeyFilter filter);

    /** Whether a key of the customer that is not revoked, other than {@code except}, has the title (case-insensitive). */
    boolean titleTaken(UUID customerId, String title, @Nullable UUID except);

    /**
     * Replaces the descriptive fields of a key that is not revoked, and writes the UPDATED event.
     *
     * @return empty when the key is revoked or gone by the time of the write
     * @throws ApiKeyException.TitleTaken as for {@link #create}
     */
    Optional<ApiKeyRow> update(UUID customerId, UUID keyId, KeyDetails details, AdminEvent event);

    /**
     * Revokes a key that is not revoked, and writes the REVOKED event.
     *
     * @return empty when the key was already revoked or is gone; the caller reads it again
     */
    Optional<ApiKeyRow> revoke(UUID customerId, UUID keyId, RevokeReason reason, @Nullable String note,
                               AdminEvent event);

    /**
     * Revokes every key of a customer or project being deleted that is not revoked yet, with reason
     * {@link RevokeReason#OWNER_DELETED}, and writes one REVOKED event per key. Keys revoked earlier
     * keep their revocation.
     *
     * @param projectId the deleted project, for its project keys only; null for every key of the
     *                  customer, project keys included
     * @return the number of keys revoked
     */
    int revokeOwned(UUID customerId, @Nullable UUID projectId, AdminEvent event);

    /** The key's events, newest first. */
    List<KeyEventRow> events(UUID keyId, int limit);

    /** Latest PLATFORM_USED event per configured key reference ({@code config[n]}). */
    Map<String, Instant> platformLastUsed();

    /**
     * A key to store; the service has validated and normalized every field.
     *
     * @param keySha256 lowercase hex SHA-256 of the key text, which is not stored
     * @param createdBy the creating key's reference
     */
    record NewKey(UUID customerId, @Nullable UUID projectId, KeyScope scope, Level level, KeyDetails details,
                  String keySha256, String keyPrefix, @Nullable UUID replacesKeyId, String createdBy,
                  Instant expiresAt) {

        public NewKey {
            Objects.requireNonNull(customerId, "customerId");
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(level, "level");
            Objects.requireNonNull(details, "details");
            Objects.requireNonNull(keySha256, "keySha256");
            Objects.requireNonNull(keyPrefix, "keyPrefix");
            Objects.requireNonNull(createdBy, "createdBy");
            Objects.requireNonNull(expiresAt, "expiresAt");
        }
    }

    /**
     * The fields of a key that can change after creation. Scope, level, project and expiry cannot:
     * a key with different power is a new key, so a key's history describes one set of permissions.
     *
     * @param allowedCidrs ranges in canonical form ({@link net.peaxy.gata.intake.security.AddressRange#cidr()})
     */
    record KeyDetails(String title, @Nullable String description, String ownerContact, List<String> allowedCidrs) {

        public KeyDetails {
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(ownerContact, "ownerContact");
            allowedCidrs = allowedCidrs == null ? List.of() : List.copyOf(allowedCidrs);
        }
    }

    /**
     * Filters of the key list; null fields do not filter.
     *
     * @param expiringBefore keys that are not revoked and expire before this instant, expired ones included
     */
    record KeyFilter(@Nullable UUID projectId, @Nullable KeyState state, Instant now,
                     @Nullable Instant expiringBefore) {

        public KeyFilter {
            Objects.requireNonNull(now, "now");
        }
    }

    /**
     * Who made an administrative change, written with it as an event.
     *
     * @param actor      the changing key's reference: a key id or {@code config[n]}
     * @param remoteAddr client address literal, or null when unknown
     * @param details    small string facts, stored as a JSON object
     */
    record AdminEvent(String actor, @Nullable String remoteAddr, Map<String, String> details) {

        public AdminEvent {
            Objects.requireNonNull(actor, "actor");
            details = details == null ? Map.of() : Map.copyOf(details);
        }
    }

    /** One row of gata_api_key_events. */
    record KeyEventRow(UUID id, KeyEvent event, @Nullable String actor, @Nullable String remoteAddr,
                       Map<String, String> details, Instant created) {

        public KeyEventRow {
            details = details == null ? Map.of() : Map.copyOf(details);
        }
    }
}
