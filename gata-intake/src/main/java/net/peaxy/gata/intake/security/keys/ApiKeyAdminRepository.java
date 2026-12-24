package net.peaxy.gata.intake.security.keys;

import net.peaxy.gata.intake.security.KeyEvent;
import net.peaxy.gata.intake.security.KeyScope;
import net.peaxy.gata.intake.security.Level;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * gata_api_keys and gata_api_key_events for key administration. Authentication's own queries are in
 * {@code ApiKeyRepository}; the two share the tables, not code, so authentication stays one small
 * query per request.
 *
 * <p>Each change and its event are one statement: a data-modifying CTE changes the key and returns
 * it, and the event is inserted from what it returned. So the event exists exactly when the change
 * does, without a transaction around two statements, and a write that matches no row (a key revoked
 * meanwhile) writes no event either.
 *
 * <p>A text block drops trailing spaces, so where a statement continues after a block, the block
 * ends with a line break rather than with a space before the closing delimiter.
 *
 * <p>allowed_cidrs is bound as a cidr[] literal and read as text[]: the ranges are canonical CIDR
 * text (digits, hex, dots, colons, a slash), so the literal needs no quoting, and text[] comes back
 * from the driver as strings rather than PGobject values.
 *
 * <p>Coded values (scope, access level, revoke reason, event) are written with {@code code()} and
 * read back with {@code valueOf}, which agree because these enums' codes are their constant names.
 * The literal {@code 'PLATFORM_USED'} in SQL is {@link KeyEvent#PLATFORM_USED}'s code written out.
 */
@Repository
public class ApiKeyAdminRepository implements ApiKeyAdminStore {

    private static final String TITLE_INDEX = "gata_api_keys_title_uk";
    private static final TypeReference<Map<String, String>> STRING_MAP = new TypeReference<>() {
    };

    /**
     * Subqueries rather than the joins of {@link #VISIBLE}, because COLUMNS is also selected from the
     * rows a write returned, where there are no joins.
     */
    private static final String OWNER_DISABLED = """
            (EXISTS (SELECT 1 FROM gata_customers oc WHERE oc.id = k.customer_id AND oc.disabled_at IS NOT NULL)
             OR EXISTS (SELECT 1 FROM gata_projects op WHERE op.id = k.project_id AND op.disabled_at IS NOT NULL))""";

    private static final String COLUMNS = """
            k.id, k.customer_id, k.project_id, k.scope, k.access_level, k.title, k.description, k.owner_contact,
            k.key_prefix, k.allowed_cidrs::text[] AS allowed_cidrs, k.replaces_key_id, k.created, k.created_by,
            k.expires_at, k.last_used_at, k.revoked_at, k.revoked_by, k.revoke_reason, k.revoke_note,
            """ + OWNER_DISABLED + " AS owner_disabled";

    /** Keys of soft-deleted customers or projects behave as if they did not exist. */
    private static final String VISIBLE = """
            JOIN gata_customers c ON c.id = k.customer_id AND c.deleted_at IS NULL
            LEFT JOIN gata_projects p ON p.id = k.project_id
            WHERE (k.project_id IS NULL OR p.deleted_at IS NULL)""";

    /** The event of the row a CTE named {@code k} returned. */
    private static final String EVENT_FROM_K = """
            INSERT INTO gata_api_key_events (key_id, key_ref, customer_id, event, actor, remote_addr, details)
            SELECT k.id, k.id::text, k.customer_id, :event, :actor, CAST(:remoteAddr AS inet), CAST(:details AS jsonb)
            FROM k""";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ApiKeyAdminRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public ApiKeyRow create(NewKey key, AdminEvent event) {
        String sql = """
                WITH k AS (
                    INSERT INTO gata_api_keys (customer_id, project_id, scope, access_level, title, description,
                                               owner_contact, key_sha256, key_prefix, allowed_cidrs, replaces_key_id,
                                               created_by, expires_at)
                    VALUES (:customerId, CAST(:projectId AS uuid), :scope, :level, :title, :description,
                            :ownerContact, :sha256, :prefix, CAST(:cidrs AS cidr[]), CAST(:replacesKeyId AS uuid),
                            :createdBy, :expiresAt)
                    RETURNING *
                ), e AS (
                """ + EVENT_FROM_K + """
                )
                SELECT
                """ + COLUMNS + "\nFROM k";
        try {
            return jdbc.sql(sql)
                    .param("customerId", key.customerId())
                    .param("projectId", key.projectId())
                    .param("scope", key.scope().code())
                    .param("level", key.level().code())
                    .param("title", key.details().title())
                    .param("description", key.details().description())
                    .param("ownerContact", key.details().ownerContact())
                    .param("sha256", key.keySha256())
                    .param("prefix", key.keyPrefix())
                    .param("cidrs", cidrArray(key.details().allowedCidrs()))
                    .param("replacesKeyId", key.replacesKeyId())
                    .param("createdBy", key.createdBy())
                    .param("expiresAt", key.expiresAt().atOffset(ZoneOffset.UTC))
                    .params(eventParams(KeyEvent.CREATED, event))
                    .query(ApiKeyAdminRepository::row)
                    .single();
        } catch (DuplicateKeyException e) {
            throw titleTakenOr(e, key.details().title());
        }
    }

    @Override
    public Optional<ApiKeyRow> find(UUID customerId, UUID keyId) {
        return jdbc.sql("SELECT " + COLUMNS + "\nFROM gata_api_keys k\n" + VISIBLE
                        + "\n  AND k.id = :id AND k.customer_id = :customerId")
                .param("id", keyId)
                .param("customerId", customerId)
                .query(ApiKeyAdminRepository::row)
                .optional();
    }

    @Override
    public Optional<ApiKeyRow> find(UUID keyId) {
        return jdbc.sql("SELECT " + COLUMNS + "\nFROM gata_api_keys k\n" + VISIBLE + "\n  AND k.id = :id")
                .param("id", keyId)
                .query(ApiKeyAdminRepository::row)
                .optional();
    }

    @Override
    public List<ApiKeyRow> list(UUID customerId, KeyFilter filter) {
        Map<String, Object> params = new HashMap<>();
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + "\nFROM gata_api_keys k\n" + VISIBLE
                + "\n  AND k.customer_id = :customerId");
        params.put("customerId", customerId);
        params.put("now", filter.now().atOffset(ZoneOffset.UTC));
        if (filter.projectId() != null) {
            sql.append("\n  AND k.project_id = :projectId");
            params.put("projectId", filter.projectId());
        }
        if (filter.state() != null) {
            sql.append(switch (filter.state()) {
                case ACTIVE -> "\n  AND k.revoked_at IS NULL AND k.expires_at > :now AND NOT " + OWNER_DISABLED;
                case DISABLED -> "\n  AND k.revoked_at IS NULL AND k.expires_at > :now AND " + OWNER_DISABLED;
                case EXPIRED -> "\n  AND k.revoked_at IS NULL AND k.expires_at <= :now";
                case REVOKED -> "\n  AND k.revoked_at IS NOT NULL";
            });
        }
        if (filter.expiringBefore() != null) {
            sql.append("\n  AND k.revoked_at IS NULL AND k.expires_at < :expiringBefore");
            params.put("expiringBefore", filter.expiringBefore().atOffset(ZoneOffset.UTC));
        }
        sql.append("\nORDER BY k.created DESC, k.id DESC");
        return jdbc.sql(sql.toString()).params(params).query(ApiKeyAdminRepository::row).list();
    }

    @Override
    public boolean titleTaken(UUID customerId, String title, @Nullable UUID except) {
        // The same expression as the unique index, so the check and the index never disagree.
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM gata_api_keys
                                       WHERE customer_id = :customerId AND lower(title) = lower(:title)
                                         AND revoked_at IS NULL AND id IS DISTINCT FROM CAST(:except AS uuid))
                        """)
                .param("customerId", customerId)
                .param("title", title)
                .param("except", except)
                .query(Boolean.class)
                .single();
    }

    @Override
    public Optional<ApiKeyRow> update(UUID customerId, UUID keyId, KeyDetails details, AdminEvent event) {
        String sql = """
                WITH k AS (
                    UPDATE gata_api_keys
                    SET title = :title, description = :description, owner_contact = :ownerContact,
                        allowed_cidrs = CAST(:cidrs AS cidr[])
                    WHERE id = :id AND customer_id = :customerId AND revoked_at IS NULL
                    RETURNING *
                ), e AS (
                """ + EVENT_FROM_K + """
                )
                SELECT
                """ + COLUMNS + "\nFROM k";
        try {
            return jdbc.sql(sql)
                    .param("id", keyId)
                    .param("customerId", customerId)
                    .param("title", details.title())
                    .param("description", details.description())
                    .param("ownerContact", details.ownerContact())
                    .param("cidrs", cidrArray(details.allowedCidrs()))
                    .params(eventParams(KeyEvent.UPDATED, event))
                    .query(ApiKeyAdminRepository::row)
                    .optional();
        } catch (DuplicateKeyException e) {
            throw titleTakenOr(e, details.title());
        }
    }

    @Override
    public Optional<ApiKeyRow> revoke(UUID customerId, UUID keyId, RevokeReason reason, @Nullable String note,
                                      AdminEvent event) {
        String sql = """
                WITH k AS (
                    UPDATE gata_api_keys
                    SET revoked_at = now(), revoked_by = :actor, revoke_reason = :reason, revoke_note = :note
                    WHERE id = :id AND customer_id = :customerId AND revoked_at IS NULL
                    RETURNING *
                ), e AS (
                """ + EVENT_FROM_K + """
                )
                SELECT
                """ + COLUMNS + "\nFROM k";
        return jdbc.sql(sql)
                .param("id", keyId)
                .param("customerId", customerId)
                .param("reason", reason.code())
                .param("note", note)
                .params(eventParams(KeyEvent.REVOKED, event))
                .query(ApiKeyAdminRepository::row)
                .optional();
    }

    @Override
    public int revokeOwned(UUID customerId, @Nullable UUID projectId, AdminEvent event) {
        // Does not look at the owners' deleted_at: it runs in the transaction that sets it, and must
        // not depend on which of the two statements comes first.
        String sql = """
                WITH k AS (
                    UPDATE gata_api_keys
                    SET revoked_at = now(), revoked_by = :actor, revoke_reason = :reason
                    WHERE customer_id = :customerId AND revoked_at IS NULL
                      AND (CAST(:projectId AS uuid) IS NULL OR project_id = CAST(:projectId AS uuid))
                    RETURNING *
                ), e AS (
                """ + EVENT_FROM_K + """
                )
                SELECT count(*) FROM k""";
        return jdbc.sql(sql)
                .param("customerId", customerId)
                .param("projectId", projectId)
                .param("reason", RevokeReason.OWNER_DELETED.code())
                .params(eventParams(KeyEvent.REVOKED, event))
                .query(Integer.class)
                .single();
    }

    @Override
    public List<KeyEventRow> events(UUID keyId, int limit) {
        return jdbc.sql("""
                        SELECT id, event, actor, host(remote_addr) AS remote_addr, details::text AS details, created
                        FROM gata_api_key_events
                        WHERE key_id = :keyId
                        ORDER BY created DESC, id DESC
                        LIMIT :limit
                        """)
                .param("keyId", keyId)
                .param("limit", limit)
                .query((rs, n) -> new KeyEventRow(rs.getObject("id", UUID.class), KeyEvent.valueOf(rs.getString("event")),
                        rs.getString("actor"), rs.getString("remote_addr"),
                        json.readValue(rs.getString("details"), STRING_MAP), instant(rs.getTimestamp("created"))))
                .list();
    }

    @Override
    public Map<String, Instant> platformLastUsed() {
        Map<String, Instant> lastUsed = new HashMap<>();
        jdbc.sql("""
                        SELECT key_ref, max(created) AS last_used
                        FROM gata_api_key_events
                        WHERE key_id IS NULL AND event = 'PLATFORM_USED'
                        GROUP BY key_ref
                        """)
                .query((rs, n) -> Map.entry(rs.getString("key_ref"), instant(rs.getTimestamp("last_used"))))
                .list()
                .forEach(e -> lastUsed.put(e.getKey(), e.getValue()));
        return lastUsed;
    }

    // ---------------------------------------------------------------- helpers

    private Map<String, Object> eventParams(KeyEvent kind, AdminEvent event) {
        Map<String, Object> params = new HashMap<>();
        params.put("event", kind.code());
        params.put("actor", event.actor());
        params.put("remoteAddr", event.remoteAddr());
        params.put("details", json.writeValueAsString(event.details()));
        return params;
    }

    /** The unique title index is the only unique constraint a request can hit; anything else is a fault. */
    private static RuntimeException titleTakenOr(DuplicateKeyException e, String title) {
        String message = e.getMostSpecificCause().getMessage();
        return message != null && message.contains(TITLE_INDEX) ? new ApiKeyException.TitleTaken(title) : e;
    }

    static String cidrArray(List<String> cidrs) {
        return "{" + String.join(",", cidrs) + "}";
    }

    private static ApiKeyRow row(ResultSet rs, int rowNum) throws SQLException {
        String reason = rs.getString("revoke_reason");
        return new ApiKeyRow(
                rs.getObject("id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                rs.getObject("project_id", UUID.class),
                KeyScope.valueOf(rs.getString("scope")),
                Level.valueOf(rs.getString("access_level")),
                rs.getString("title"),
                rs.getString("description"),
                rs.getString("owner_contact"),
                rs.getString("key_prefix"),
                strings(rs.getArray("allowed_cidrs")),
                rs.getObject("replaces_key_id", UUID.class),
                instant(rs.getTimestamp("created")),
                rs.getString("created_by"),
                instant(rs.getTimestamp("expires_at")),
                instant(rs.getTimestamp("last_used_at")),
                instant(rs.getTimestamp("revoked_at")),
                rs.getString("revoked_by"),
                reason == null ? null : RevokeReason.valueOf(reason),
                rs.getString("revoke_note"),
                rs.getBoolean("owner_disabled"));
    }

    private static @Nullable Instant instant(@Nullable Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static List<String> strings(@Nullable Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
