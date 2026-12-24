package net.peaxy.gata.intake.security;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * gata_api_keys and gata_api_key_events, as authentication needs them: one lookup by hash per
 * request, and the writes authentication makes. The key text is never stored or returned; only its
 * hash and prefix. Key administration has its own queries in {@code keys.ApiKeyAdminRepository}.
 *
 * <p>Coded values are written with {@code code()} and read back with {@code valueOf}, which agree
 * because these enums' codes are their constant names.
 */
@Repository
public class ApiKeyRepository implements ApiKeyStore {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ApiKeyRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * One lookup by the unique hash index; the owners are primary-key lookups. A key of a soft-deleted
     * or disabled customer or project is returned with its {@link OwnerState} rather than hidden, so a
     * try with it is refused and recorded. allowed_cidrs is read as text[] so the driver returns
     * strings rather than PGobject values.
     */
    @Override
    public Optional<StoredKey> findByHash(String sha256) {
        return jdbc.sql("""
                        SELECT k.id, k.customer_id, k.project_id, k.scope, k.access_level, k.expires_at,
                               k.revoked_at, k.allowed_cidrs::text[] AS allowed_cidrs,
                               (c.deleted_at IS NOT NULL OR p.deleted_at IS NOT NULL) AS owner_deleted,
                               (c.disabled_at IS NOT NULL OR p.disabled_at IS NOT NULL) AS owner_disabled
                        FROM gata_api_keys k
                        JOIN gata_customers c ON c.id = k.customer_id
                        LEFT JOIN gata_projects p ON p.id = k.project_id
                        WHERE k.key_sha256 = :sha256
                        """)
                .param("sha256", sha256)
                .query((rs, n) -> storedKey(rs))
                .optional();
    }

    @Override
    public void touch(UUID keyId) {
        jdbc.sql("UPDATE gata_api_keys SET last_used_at = now() WHERE id = :id")
                .param("id", keyId)
                .update();
    }

    @Override
    public void recordEvent(KeyEventRecord event) {
        jdbc.sql("""
                        INSERT INTO gata_api_key_events (key_id, key_ref, customer_id, event, actor, remote_addr, details)
                        VALUES (CAST(:keyId AS uuid), :keyRef, CAST(:customerId AS uuid), :event, :actor,
                                CAST(:remoteAddr AS inet), CAST(:details AS jsonb))
                        """)
                .param("keyId", event.keyId())
                .param("keyRef", event.keyRef())
                .param("customerId", event.customerId())
                .param("event", event.event().code())
                .param("actor", event.actor())
                .param("remoteAddr", event.remoteAddr())
                .param("details", json.writeValueAsString(event.details()))
                .update();
    }

    private static StoredKey storedKey(ResultSet rs) throws SQLException {
        return new StoredKey(
                rs.getObject("id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                rs.getObject("project_id", UUID.class),
                KeyScope.valueOf(rs.getString("scope")),
                Level.valueOf(rs.getString("access_level")),
                rs.getTimestamp("expires_at").toInstant(),
                instant(rs.getTimestamp("revoked_at")),
                rs.getBoolean("owner_deleted") ? OwnerState.DELETED
                        : rs.getBoolean("owner_disabled") ? OwnerState.DISABLED : OwnerState.LIVE,
                strings(rs.getArray("allowed_cidrs")));
    }

    private static @Nullable Instant instant(@Nullable Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static List<String> strings(@Nullable Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
