package net.peaxy.gata.intake.sync;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** gata_sync_keys. The key text is never stored or returned; only its hash and prefix. */
@Repository
public class SyncKeyRepository {

    /** A key as lists show it. */
    public record KeyRow(UUID id, UUID projectId, String label, String prefix, Instant created,
                         @Nullable Instant lastUsedAt, @Nullable Instant revokedAt) {
    }

    private final JdbcClient jdbc;

    public SyncKeyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Locks the project row so two concurrent creates cannot both pass the two-key limit. */
    public boolean lockProject(UUID projectId) {
        return jdbc.sql("SELECT id FROM gata_projects WHERE id = :id AND deleted_at IS NULL FOR UPDATE")
                .param("id", projectId).query(UUID.class).optional().isPresent();
    }

    public int activeCount(UUID projectId) {
        return jdbc.sql("SELECT count(*) FROM gata_sync_keys WHERE project_id = :id AND revoked_at IS NULL")
                .param("id", projectId).query(Integer.class).single();
    }

    public KeyRow insert(UUID projectId, String label, String sha256, String prefix) {
        return jdbc.sql("""
                        INSERT INTO gata_sync_keys (project_id, label, key_sha256, key_prefix)
                        VALUES (:project, :label, :sha, :prefix)
                        RETURNING id, project_id, label, key_prefix, created, last_used_at, revoked_at
                        """)
                .param("project", projectId).param("label", label).param("sha", sha256).param("prefix", prefix)
                .query((rs, n) -> row(rs)).single();
    }

    public List<KeyRow> list(UUID projectId) {
        return jdbc.sql("""
                        SELECT id, project_id, label, key_prefix, created, last_used_at, revoked_at
                        FROM gata_sync_keys WHERE project_id = :id ORDER BY created
                        """)
                .param("id", projectId).query((rs, n) -> row(rs)).list();
    }

    public boolean revoke(UUID projectId, UUID keyId) {
        return jdbc.sql("UPDATE gata_sync_keys SET revoked_at = now() WHERE id = :id AND project_id = :project AND revoked_at IS NULL")
                .param("id", keyId).param("project", projectId).update() == 1;
    }

    /** The active key with this hash, by the unique index. */
    public Optional<SyncPrincipal> findActive(String sha256) {
        return jdbc.sql("SELECT id, project_id FROM gata_sync_keys WHERE key_sha256 = :sha AND revoked_at IS NULL")
                .param("sha", sha256)
                .query((rs, n) -> new SyncPrincipal(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class)))
                .optional();
    }

    public void touch(UUID keyId) {
        jdbc.sql("UPDATE gata_sync_keys SET last_used_at = now() WHERE id = :id").param("id", keyId).update();
    }

    private static KeyRow row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new KeyRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class), rs.getString("label"),
                rs.getString("key_prefix"), rs.getTimestamp("created").toInstant(), instant(rs.getTimestamp("last_used_at")),
                instant(rs.getTimestamp("revoked_at")));
    }

    private static @Nullable Instant instant(@Nullable Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
