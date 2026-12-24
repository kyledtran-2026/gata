package net.peaxy.gata.intake.source;

import net.peaxy.gata.intake.ingestion.model.DocumentStatus;
import net.peaxy.gata.intake.ingestion.model.RetireReason;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * SQL for sources, syncs, and the retirement of a source's documents. Leases follow the worker's
 * pattern (RunRepository): a claim with FOR UPDATE SKIP LOCKED, and every later update guarded by
 * {@code locked_by = :workerId}, so an instance that lost its lease cannot overwrite the new owner's state.
 *
 * <p>Coded values (source type, sync trigger and status, retire reason) are written with
 * {@code code()} and read back with {@code valueOf}, which agree because these enums' codes are their
 * constant names. Literals in the SQL ({@code 'UPLOAD'}, {@code 'RUNNING'}, {@code 'FAILED'},
 * {@code 'ACTIVE'}, {@code 'RETIRED'}, {@code 'MANUAL'}, {@code 'PARENT'}) are those codes written out.
 */
@Repository
public class SourceRepository {

    /** Active and retired documents of one source, for listings. */
    public record DocumentCounts(int active, int retired) {
        static final DocumentCounts NONE = new DocumentCounts(0, 0);
    }

    private static final String SOURCE_COLUMNS = """
            id, project_id, type, name, config::text AS config, secret_ref,
            extract(epoch FROM sync_interval)::bigint AS interval_seconds, next_sync_at, locked_by, lease_expires_at,
            created, updated""";

    private static final String SYNC_COLUMNS = """
            id, source_id, trigger, status, allow_retire, worker_id, started_at, finished_at, listed, new_documents,
            new_versions, unchanged, token_only, restored, retired, retire_blocked, skipped, unsupported, failed, error,
            failures::text AS failures""";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final RowMapper<SourceRow> sourceMapper;
    private final RowMapper<SyncRow> syncMapper;

    public SourceRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
        this.sourceMapper = this::source;
        this.syncMapper = this::sync;
    }

    // ---------------------------------------------------------------- sources

    public Optional<SourceRow> find(UUID sourceId) {
        return jdbc.sql("SELECT " + SOURCE_COLUMNS + " FROM gata_sources WHERE id = :id AND deleted_at IS NULL")
                .param("id", sourceId)
                .query(sourceMapper)
                .optional();
    }

    /** The project's live sources, the upload source first. */
    public List<SourceRow> list(UUID projectId) {
        return jdbc.sql("SELECT " + SOURCE_COLUMNS + """
                         FROM gata_sources
                        WHERE project_id = :projectId AND deleted_at IS NULL
                        ORDER BY (type = 'UPLOAD') DESC, lower(name)
                        """)
                .param("projectId", projectId)
                .query(sourceMapper)
                .list();
    }

    /**
     * Inserts a pulled source. With an interval, its first scheduled sync is due at once.
     *
     * @throws org.springframework.dao.DuplicateKeyException when a live source of the project has the name
     */
    public SourceRow insert(UUID projectId, SourceType type, String name, Map<String, Object> config,
                            @Nullable String secretRef, @Nullable Duration syncInterval) {
        return jdbc.sql("""
                        INSERT INTO gata_sources (project_id, type, name, config, secret_ref, sync_interval, next_sync_at)
                        VALUES (:projectId, :type, :name, CAST(:config AS jsonb), :secretRef,
                                make_interval(secs => CAST(:intervalSeconds AS double precision)),
                                CASE WHEN CAST(:intervalSeconds AS double precision) IS NULL THEN NULL ELSE now() END)
                        RETURNING\s""" + SOURCE_COLUMNS)
                .param("projectId", projectId)
                .param("type", type.code())
                .param("name", name)
                .param("config", json.writeValueAsString(config))
                .param("secretRef", secretRef)
                .param("intervalSeconds", syncInterval == null ? null : syncInterval.toSeconds())
                .query(sourceMapper)
                .single();
    }

    /**
     * Replaces a source's name, config, credential reference and interval. A changed source is
     * synced soon: with an interval, its next sync is due at once.
     */
    public Optional<SourceRow> update(UUID sourceId, String name, Map<String, Object> config, @Nullable String secretRef,
                                      @Nullable Duration syncInterval) {
        return jdbc.sql("""
                        UPDATE gata_sources
                        SET name = :name, config = CAST(:config AS jsonb), secret_ref = :secretRef,
                            sync_interval = make_interval(secs => CAST(:intervalSeconds AS double precision)),
                            next_sync_at = CASE WHEN CAST(:intervalSeconds AS double precision) IS NULL THEN NULL ELSE now() END
                        WHERE id = :id AND deleted_at IS NULL
                        RETURNING\s""" + SOURCE_COLUMNS)
                .param("id", sourceId)
                .param("name", name)
                .param("config", json.writeValueAsString(config))
                .param("secretRef", secretRef)
                .param("intervalSeconds", syncInterval == null ? null : syncInterval.toSeconds())
                .query(sourceMapper)
                .optional();
    }

    /**
     * Soft deletes the source and retires its active documents as MANUAL, in one transaction, so a
     * sync of it that is still running cannot bring them back. Returns the documents retired, or
     * empty when the source does not exist.
     */
    @Transactional
    public Optional<Integer> softDelete(UUID sourceId) {
        int deleted = jdbc.sql("""
                        UPDATE gata_sources SET deleted_at = now(), next_sync_at = NULL
                        WHERE id = :id AND deleted_at IS NULL
                        """)
                .param("id", sourceId)
                .update();
        if (deleted == 0) {
            return Optional.empty();
        }
        return Optional.of(jdbc.sql("""
                        UPDATE gata_documents
                        SET status = 'RETIRED', retired_at = now(), retired_reason = 'MANUAL'
                        WHERE source_id = :id AND status = 'ACTIVE'
                        """)
                .param("id", sourceId)
                .update());
    }

    public Map<UUID, DocumentCounts> documentCounts(Collection<UUID> sourceIds) {
        if (sourceIds.isEmpty()) {
            return Map.of();
        }
        record Row(UUID sourceId, DocumentCounts counts) {
        }
        Map<UUID, DocumentCounts> counts = new HashMap<>();
        jdbc.sql("""
                        SELECT source_id, count(*) FILTER (WHERE status = 'ACTIVE') AS active,
                               count(*) FILTER (WHERE status = 'RETIRED') AS retired
                        FROM gata_documents
                        WHERE source_id = ANY (CAST(:ids AS uuid[]))
                        GROUP BY source_id
                        """)
                .param("ids", uuidArray(sourceIds))
                .query((rs, n) -> new Row(rs.getObject("source_id", UUID.class),
                        new DocumentCounts(rs.getInt("active"), rs.getInt("retired"))))
                .list()
                .forEach(row -> counts.put(row.sourceId(), row.counts()));
        sourceIds.forEach(id -> counts.putIfAbsent(id, DocumentCounts.NONE));
        return counts;
    }

    // ---------------------------------------------------------------- leases

    /**
     * Claims up to {@code limit} pulled sources whose next sync is due and that no live sync holds.
     * SKIP LOCKED keeps instances from claiming the same source. Sources of a disabled or deleted
     * project are left out and keep their next_sync_at, so an overdue sync runs soon after enabling.
     */
    public List<UUID> claimDue(int limit, String workerId, Duration lease) {
        return jdbc.sql("""
                        WITH candidates AS (
                            SELECT id
                            FROM gata_sources
                            WHERE deleted_at IS NULL AND type <> 'UPLOAD'
                              AND next_sync_at IS NOT NULL AND next_sync_at <= now()
                              AND (locked_by IS NULL OR lease_expires_at < now())
                              AND project_id IN (SELECT lp.project_id FROM v_gata_live_projects lp)
                            ORDER BY next_sync_at
                            LIMIT :limit
                            FOR UPDATE SKIP LOCKED
                        )
                        UPDATE gata_sources s
                        SET locked_by = :workerId, lease_expires_at = now() + make_interval(secs => :leaseSeconds)
                        FROM candidates c
                        WHERE s.id = c.id
                        RETURNING s.id
                        """)
                .param("limit", limit)
                .param("workerId", workerId)
                .param("leaseSeconds", lease.toSeconds())
                .query(UUID.class)
                .list();
    }

    /** Claims one source for an API sync. False when it is not a live pulled source of a live project, or a live sync holds it. */
    public boolean claim(UUID sourceId, String workerId, Duration lease) {
        return jdbc.sql("""
                        UPDATE gata_sources
                        SET locked_by = :workerId, lease_expires_at = now() + make_interval(secs => :leaseSeconds)
                        WHERE id = :id AND deleted_at IS NULL AND type <> 'UPLOAD'
                          AND (locked_by IS NULL OR lease_expires_at < now())
                          AND project_id IN (SELECT lp.project_id FROM v_gata_live_projects lp)
                        """)
                .param("id", sourceId)
                .param("workerId", workerId)
                .param("leaseSeconds", lease.toSeconds())
                .update() == 1;
    }

    /** Extends the lease. False means another instance owns the source now. */
    public boolean heartbeat(UUID sourceId, String workerId, Duration lease) {
        return jdbc.sql("""
                        UPDATE gata_sources
                        SET lease_expires_at = now() + make_interval(secs => :leaseSeconds)
                        WHERE id = :id AND locked_by = :workerId
                        """)
                .param("id", sourceId)
                .param("workerId", workerId)
                .param("leaseSeconds", lease.toSeconds())
                .update() == 1;
    }

    /** Ends the claim and schedules the next sync from now, if the source has an interval and still exists. */
    public void release(UUID sourceId, String workerId) {
        jdbc.sql("""
                        UPDATE gata_sources
                        SET locked_by = NULL, lease_expires_at = NULL,
                            next_sync_at = CASE WHEN sync_interval IS NULL OR deleted_at IS NOT NULL THEN NULL
                                                ELSE now() + sync_interval END
                        WHERE id = :id AND locked_by = :workerId
                        """)
                .param("id", sourceId)
                .param("workerId", workerId)
                .update();
    }

    // ---------------------------------------------------------------- syncs

    /** Closes syncs left RUNNING by an instance whose lease expired; called right after a claim. */
    public void failStaleSyncs(UUID sourceId) {
        jdbc.sql("""
                        UPDATE gata_source_syncs
                        SET status = 'FAILED', finished_at = now(),
                            error = 'Lease expired: the instance running the sync stopped'
                        WHERE source_id = :id AND status = 'RUNNING'
                        """)
                .param("id", sourceId)
                .update();
    }

    public UUID insertSync(UUID sourceId, SyncTrigger trigger, boolean allowRetire, String workerId) {
        return jdbc.sql("""
                        INSERT INTO gata_source_syncs (source_id, trigger, allow_retire, worker_id)
                        VALUES (:sourceId, :trigger, :allowRetire, :workerId)
                        RETURNING id
                        """)
                .param("sourceId", sourceId)
                .param("trigger", trigger.code())
                .param("allowRetire", allowRetire)
                .param("workerId", workerId)
                .query(UUID.class)
                .single();
    }

    public void finishSync(UUID syncId, SyncStatus status, SyncCounts c, @Nullable String error, List<SyncFailure> failures) {
        jdbc.sql("""
                        UPDATE gata_source_syncs
                        SET status = :status, finished_at = now(), listed = :listed, new_documents = :newDocuments,
                            new_versions = :newVersions, unchanged = :unchanged, token_only = :tokenOnly,
                            restored = :restored, retired = :retired, retire_blocked = :retireBlocked,
                            skipped = :skipped, unsupported = :unsupported, failed = :failed, error = :error,
                            failures = CAST(:failures AS jsonb)
                        WHERE id = :id AND status = 'RUNNING'
                        """)
                .param("id", syncId)
                .param("status", status.code())
                .param("listed", c.listed())
                .param("newDocuments", c.newDocuments())
                .param("newVersions", c.newVersions())
                .param("unchanged", c.unchanged())
                .param("tokenOnly", c.tokenOnly())
                .param("restored", c.restored())
                .param("retired", c.retired())
                .param("retireBlocked", c.retireBlocked())
                .param("skipped", c.skipped())
                .param("unsupported", c.unsupported())
                .param("failed", c.failed())
                .param("error", error)
                .param("failures", json.writeValueAsString(failures))
                .update();
    }

    public Optional<SyncRow> findSync(UUID syncId) {
        return jdbc.sql("SELECT " + SYNC_COLUMNS + " FROM gata_source_syncs WHERE id = :id")
                .param("id", syncId)
                .query(syncMapper)
                .optional();
    }

    public List<SyncRow> syncs(UUID sourceId, int limit) {
        return jdbc.sql("SELECT " + SYNC_COLUMNS + """
                         FROM gata_source_syncs
                        WHERE source_id = :id
                        ORDER BY started_at DESC
                        LIMIT :limit
                        """)
                .param("id", sourceId)
                .param("limit", limit)
                .query(syncMapper)
                .list();
    }

    /** The latest sync of each source that has one. */
    public Map<UUID, SyncRow> lastSyncs(Collection<UUID> sourceIds) {
        if (sourceIds.isEmpty()) {
            return Map.of();
        }
        return jdbc.sql("SELECT DISTINCT ON (source_id) " + SYNC_COLUMNS + """
                         FROM gata_source_syncs
                        WHERE source_id = ANY (CAST(:ids AS uuid[]))
                        ORDER BY source_id, started_at DESC
                        """)
                .param("ids", uuidArray(sourceIds))
                .query(syncMapper)
                .list()
                .stream()
                .collect(Collectors.toMap(SyncRow::sourceId, s -> s, (a, b) -> a, LinkedHashMap::new));
    }

    // ---------------------------------------------------------------- documents of a source

    public List<SourceDocument> documents(UUID sourceId) {
        return jdbc.sql("""
                        SELECT id, external_id, status, retired_reason, parent_document_id
                        FROM gata_documents
                        WHERE source_id = :id
                        """)
                .param("id", sourceId)
                .query((rs, n) -> new SourceDocument(rs.getObject("id", UUID.class), rs.getString("external_id"),
                        DocumentStatus.valueOf(rs.getString("status")), reason(rs),
                        rs.getObject("parent_document_id", UUID.class)))
                .list();
    }

    /**
     * Retires the given documents that are still ACTIVE, and every ACTIVE descendant as PARENT, in
     * one transaction. Returns the number of documents retired. A document retired by hand during
     * the sync is left as it is.
     */
    @Transactional
    public int retireWithDescendants(Collection<UUID> documentIds, RetireReason reason) {
        if (documentIds.isEmpty()) {
            return 0;
        }
        int retired = jdbc.sql("""
                        UPDATE gata_documents
                        SET status = 'RETIRED', retired_at = now(), retired_reason = :reason
                        WHERE id = ANY (CAST(:ids AS uuid[])) AND status = 'ACTIVE'
                        """)
                .param("ids", uuidArray(documentIds))
                .param("reason", reason.code())
                .update();
        return retired + retireDescendants(documentIds);
    }

    /** Retires the ACTIVE descendants of the given documents as PARENT. */
    public int retireDescendants(Collection<UUID> documentIds) {
        return jdbc.sql("""
                        WITH RECURSIVE tree AS (
                            SELECT id FROM gata_documents WHERE parent_document_id = ANY (CAST(:ids AS uuid[]))
                            UNION
                            SELECT d.id FROM gata_documents d JOIN tree t ON d.parent_document_id = t.id
                        )
                        UPDATE gata_documents d
                        SET status = 'RETIRED', retired_at = now(), retired_reason = 'PARENT'
                        FROM tree
                        WHERE d.id = tree.id AND d.status = 'ACTIVE'
                        """)
                .param("ids", uuidArray(documentIds))
                .update();
    }

    /** Restores the descendants of the given documents that were retired because of a parent. */
    public int restoreDescendants(Collection<UUID> documentIds) {
        return jdbc.sql("""
                        WITH RECURSIVE tree AS (
                            SELECT id FROM gata_documents WHERE parent_document_id = ANY (CAST(:ids AS uuid[]))
                            UNION
                            SELECT d.id FROM gata_documents d JOIN tree t ON d.parent_document_id = t.id
                        )
                        UPDATE gata_documents d
                        SET status = 'ACTIVE', retired_at = NULL, retired_reason = NULL
                        FROM tree
                        WHERE d.id = tree.id AND d.status = 'RETIRED' AND d.retired_reason = 'PARENT'
                        """)
                .param("ids", uuidArray(documentIds))
                .update();
    }

    // ---------------------------------------------------------------- mapping

    private SourceRow source(ResultSet rs, int n) throws SQLException {
        long intervalSeconds = rs.getLong("interval_seconds");
        Duration interval = rs.wasNull() ? null : Duration.ofSeconds(intervalSeconds);
        return new SourceRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                SourceType.valueOf(rs.getString("type")), rs.getString("name"), jsonObject(rs.getString("config")),
                rs.getString("secret_ref"), interval, instant(rs, "next_sync_at"), rs.getString("locked_by"),
                instant(rs, "lease_expires_at"), instant(rs, "created"), instant(rs, "updated"));
    }

    private SyncRow sync(ResultSet rs, int n) throws SQLException {
        SyncCounts counts = new SyncCounts(rs.getInt("listed"), rs.getInt("new_documents"), rs.getInt("new_versions"),
                rs.getInt("unchanged"), rs.getInt("token_only"), rs.getInt("restored"), rs.getInt("retired"),
                rs.getInt("retire_blocked"), rs.getInt("skipped"), rs.getInt("unsupported"), rs.getInt("failed"));
        String failures = rs.getString("failures");
        return new SyncRow(rs.getObject("id", UUID.class), rs.getObject("source_id", UUID.class),
                SyncTrigger.valueOf(rs.getString("trigger")), SyncStatus.valueOf(rs.getString("status")),
                rs.getBoolean("allow_retire"), rs.getString("worker_id"), instant(rs, "started_at"),
                instant(rs, "finished_at"), counts, rs.getString("error"),
                failures == null ? List.of() : List.of(json.readValue(failures, SyncFailure[].class)));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> jsonObject(@Nullable String text) {
        return text == null ? Map.of() : json.readValue(text, LinkedHashMap.class);
    }

    private static @Nullable RetireReason reason(ResultSet rs) throws SQLException {
        String value = rs.getString("retired_reason");
        return value == null ? null : RetireReason.valueOf(value);
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    /** A Postgres array literal; ids are UUIDs, so no element needs quoting. */
    static String uuidArray(Collection<UUID> ids) {
        return ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
    }
}
