package net.peaxy.gata.intake.release;

import net.peaxy.gata.core.release.Channel;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * gata_releases, gata_release_documents and gata_evaluation_sets. The package's records are read by
 * {@link ReleaseRecords}.
 *
 * <p>Channels and statuses are bound by their codes. The status literals in the SQL below
 * ({@code 'BUILDING'}, {@code 'BUILT'}, {@code 'FAILED'}) are the same codes written out, because they
 * are part of the statement text.
 */
@Repository
public class ReleaseRepository {

    /** The project and its customer, with the object names the release name is built from. */
    public record ProjectInfo(UUID id, String name, String objectName, @Nullable String description, UUID customerId,
                              String customerName, String customerObjectName) {
    }

    static final String COLUMNS = """
            id, project_id, sequence, name, channel, status, complete, space_fingerprint, build_version, package_key,
            package_size, package_sha256, key_id, error, created, finished_at, published_at, retired_at""";

    static final RowMapper<ReleaseRow> ROW = (rs, n) -> new ReleaseRow(rs.getObject("id", UUID.class),
            rs.getObject("project_id", UUID.class), rs.getInt("sequence"), rs.getString("name"),
            Channel.valueOf(rs.getString("channel")), ReleaseStatus.valueOf(rs.getString("status")),
            rs.getObject("complete", Boolean.class),
            rs.getString("space_fingerprint"), rs.getString("build_version"), rs.getString("package_key"),
            rs.getObject("package_size", Long.class), rs.getString("package_sha256"), rs.getString("key_id"),
            rs.getString("error"), instant(rs.getTimestamp("created")), instant(rs.getTimestamp("finished_at")),
            instant(rs.getTimestamp("published_at")), instant(rs.getTimestamp("retired_at")));

    private final JdbcClient jdbc;

    public ReleaseRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Locks the project row, so two builds of one project take their sequence numbers one after the other. */
    public Optional<ProjectInfo> lockProject(UUID projectId) {
        return jdbc.sql("""
                        SELECT p.id, p.name, p.object_name, p.description, c.id AS customer_id, c.name AS customer_name,
                               c.object_name AS customer_object_name
                        FROM gata_projects p
                        JOIN gata_customers c ON c.id = p.customer_id
                        WHERE p.id = :projectId AND p.deleted_at IS NULL
                        FOR UPDATE OF p
                        """)
                .param("projectId", projectId)
                .query((rs, n) -> new ProjectInfo(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("object_name"), rs.getString("description"), rs.getObject("customer_id", UUID.class),
                        rs.getString("customer_name"), rs.getString("customer_object_name")))
                .optional();
    }

    /** Every ACTIVE document with its active run and that run's embedding record in the space. */
    public List<ReleaseCandidate> candidates(UUID projectId, short spaceId) {
        return jdbc.sql("""
                        SELECT d.id, d.original_filename, d.release_required, v.id AS version_id,
                               coalesce(v.version_no, 0) AS version_no, r.id AS run_id,
                               (SELECT count(*) FROM gata_chunks c WHERE c.ingestion_run_id = r.id) AS chunks,
                               re.vectors, re.question_vectors,
                               (SELECT count(*) FROM gata_chunk_questions q JOIN gata_chunks c ON c.id = q.chunk_id
                                WHERE c.ingestion_run_id = r.id) AS questions
                        FROM gata_documents d
                        LEFT JOIN gata_ingestion_runs r ON r.id = d.active_run_id AND r.completed_at IS NOT NULL
                        LEFT JOIN gata_document_versions v ON v.id = r.version_id
                        LEFT JOIN gata_run_embeddings re ON re.ingestion_run_id = r.id AND re.space_id = :spaceId
                        WHERE d.project_id = :projectId AND d.status = 'ACTIVE'
                        ORDER BY d.id
                        """)
                .param("projectId", projectId)
                .param("spaceId", spaceId)
                .query((rs, n) -> new ReleaseCandidate(rs.getObject("id", UUID.class), rs.getString("original_filename"),
                        rs.getBoolean("release_required"), rs.getObject("version_id", UUID.class), rs.getInt("version_no"),
                        rs.getObject("run_id", UUID.class), rs.getInt("chunks"), rs.getObject("vectors", Integer.class),
                        rs.getInt("questions"), rs.getObject("question_vectors", Integer.class)))
                .list();
    }

    /** One above the highest sequence the project ever had; call with the project row locked. */
    public int nextSequence(UUID projectId) {
        return jdbc.sql("SELECT coalesce(max(sequence), 0) + 1 FROM gata_releases WHERE project_id = :projectId")
                .param("projectId", projectId).query(Integer.class).single();
    }

    public boolean building(UUID projectId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM gata_releases WHERE project_id = :projectId AND status = 'BUILDING')")
                .param("projectId", projectId).query(Boolean.class).single();
    }

    public UUID insertBuilding(UUID projectId, int sequence, String name, Channel channel, boolean complete,
                               short spaceId, String fingerprint, String buildVersion, String workerId, String settingsJson) {
        return jdbc.sql("""
                        INSERT INTO gata_releases (project_id, sequence, name, channel, complete, space_id, space_fingerprint,
                            build_version, worker_id, settings)
                        VALUES (:projectId, :sequence, :name, :channel, :complete, :spaceId, :fingerprint, :build, :worker,
                            CAST(:settings AS jsonb))
                        RETURNING id
                        """)
                .param("projectId", projectId).param("sequence", sequence).param("name", name)
                .param("channel", channel.code()).param("complete", complete).param("spaceId", spaceId)
                .param("fingerprint", fingerprint).param("build", buildVersion).param("worker", workerId)
                .param("settings", settingsJson)
                .query(UUID.class).single();
    }

    /** Pins the included runs at once, so nothing deletes them while the package is written. */
    public void insertDocuments(UUID releaseId, ReleaseDecision decision) {
        for (ReleaseCandidate c : decision.included()) {
            insertDocument(releaseId, c, null);
        }
        for (ReleaseDecision.Excluded e : decision.excluded()) {
            insertDocument(releaseId, e.candidate(), e.reason().code());
        }
    }

    private void insertDocument(UUID releaseId, ReleaseCandidate c, @Nullable String reason) {
        boolean included = reason == null;
        jdbc.sql("""
                        INSERT INTO gata_release_documents (release_id, document_id, included, required, exclusion_reason,
                            version_id, version_no, run_id)
                        VALUES (:releaseId, :documentId, :included, :required, :reason, :versionId, :versionNo, :runId)
                        """)
                .param("releaseId", releaseId).param("documentId", c.documentId()).param("included", included)
                .param("required", c.required()).param("reason", reason)
                .param("versionId", included ? c.versionId() : null)
                .param("versionNo", included ? c.versionNo() : null)
                .param("runId", included ? c.runId() : null)
                .update();
    }

    public void markBuilt(UUID releaseId, String manifestJson, byte[] manifestBytes, byte @Nullable [] signature,
                          String packageKey, long size, String sha256, @Nullable String keyId) {
        jdbc.sql("""
                        UPDATE gata_releases
                        SET status = 'BUILT', finished_at = now(), manifest = CAST(:manifest AS jsonb),
                            manifest_bytes = :bytes, manifest_signature = :signature, package_key = :key,
                            package_size = :size, package_sha256 = :sha, key_id = :keyId
                        WHERE id = :id AND status = 'BUILDING'
                        """)
                .param("id", releaseId).param("manifest", manifestJson).param("bytes", manifestBytes)
                .param("signature", signature).param("key", packageKey).param("size", size)
                .param("sha", sha256).param("keyId", keyId)
                .update();
    }

    public void markFailed(UUID releaseId, String error) {
        jdbc.sql("UPDATE gata_releases SET status = 'FAILED', finished_at = now(), error = :error WHERE id = :id AND status = 'BUILDING'")
                .param("id", releaseId).param("error", error).update();
    }

    /** Closes builds an earlier process of this worker left BUILDING; their packages were never finished. */
    public int failAbandoned(String workerId) {
        return jdbc.sql("""
                        UPDATE gata_releases SET status = 'FAILED', finished_at = now(),
                            error = 'The build stopped with its instance; build the release again'
                        WHERE status = 'BUILDING' AND worker_id = :worker
                        """)
                .param("worker", workerId).update();
    }

    /**
     * Moves a release from one status to the next; false when it was not in {@code from}. Publishing
     * and retiring stamp their time, as the table's checks require.
     */
    public boolean transition(UUID releaseId, ReleaseStatus from, ReleaseStatus to) {
        String stamp = switch (to) {
            case PUBLISHED -> ", published_at = now()";
            case RETIRED -> ", retired_at = now()";
            case BUILDING, BUILT, FAILED -> "";
        };
        return jdbc.sql("UPDATE gata_releases SET status = :to" + stamp + " WHERE id = :id AND status = :from")
                .param("id", releaseId).param("from", from.code()).param("to", to.code()).update() == 1;
    }

    public boolean delete(UUID releaseId) {
        return jdbc.sql("DELETE FROM gata_releases WHERE id = :id AND status IN ('BUILT', 'FAILED')")
                .param("id", releaseId).update() == 1;
    }

    public Optional<ReleaseRow> find(UUID releaseId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gata_releases WHERE id = :id").param("id", releaseId).query(ROW).optional();
    }

    /** manifest.json and manifest.sig as written to the package; empty until the release is BUILT. */
    public record ManifestBytes(byte[] manifest, byte @Nullable [] signature) {
    }

    public Optional<ManifestBytes> manifest(UUID releaseId) {
        return jdbc.sql("SELECT manifest_bytes, manifest_signature FROM gata_releases WHERE id = :id AND manifest_bytes IS NOT NULL")
                .param("id", releaseId)
                .query((rs, n) -> new ManifestBytes(rs.getBytes("manifest_bytes"), rs.getBytes("manifest_signature")))
                .optional();
    }

    public List<ReleaseRow> list(UUID projectId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gata_releases WHERE project_id = :projectId ORDER BY sequence DESC")
                .param("projectId", projectId).query(ROW).list();
    }

    /** A project's PUBLISHED releases by sequence, of the given channels (all when empty), after a sequence. */
    public List<PublishedRelease> listPublished(UUID projectId,
            java.util.Set<Channel> channels, int after) {
        String[] names = (channels.isEmpty() ? java.util.EnumSet.allOf(Channel.class) : channels).stream()
                .map(Channel::code).toArray(String[]::new);
        return jdbc.sql("""
                        SELECT id, name, sequence, channel, complete, created, manifest ->> 'formatVersion' AS format_version,
                               space_fingerprint, package_size, package_sha256, key_id
                        FROM gata_releases
                        WHERE project_id = :projectId AND status = 'PUBLISHED' AND sequence > :after
                          AND channel = ANY (:channels)
                        ORDER BY sequence
                        """)
                .param("projectId", projectId).param("after", after).param("channels", names)
                .query((rs, n) -> new PublishedRelease(rs.getObject("id", UUID.class),
                        rs.getString("name"), rs.getInt("sequence"), Channel.valueOf(rs.getString("channel")),
                        rs.getBoolean("complete"), rs.getTimestamp("created").toInstant(), rs.getString("format_version"),
                        rs.getString("space_fingerprint"), rs.getLong("package_size"), rs.getString("package_sha256"),
                        rs.getString("key_id")))
                .list();
    }

    public boolean setReleaseRequired(UUID documentId, boolean required) {
        return jdbc.sql("UPDATE gata_documents SET release_required = :required WHERE id = :id")
                .param("id", documentId).param("required", required).update() == 1;
    }

    public Optional<String> evaluationSet(UUID projectId) {
        return jdbc.sql("SELECT question_set::text FROM gata_evaluation_sets WHERE project_id = :projectId")
                .param("projectId", projectId).query(String.class).optional();
    }

    public void putEvaluationSet(UUID projectId, String questionSetJson, int questions) {
        jdbc.sql("""
                        INSERT INTO gata_evaluation_sets (project_id, question_set, questions)
                        VALUES (:projectId, CAST(:set AS jsonb), :questions)
                        ON CONFLICT (project_id) DO UPDATE SET question_set = EXCLUDED.question_set, questions = EXCLUDED.questions
                        """)
                .param("projectId", projectId).param("set", questionSetJson).param("questions", questions).update();
    }

    /** The project's query instruction, or null when it uses the configured default. */
    public Optional<String> queryInstruction(UUID projectId) {
        return jdbc.sql("""
                        SELECT instruction FROM gata_project_query_instructions
                        WHERE project_id = :projectId AND retired_at IS NULL
                        """)
                .param("projectId", projectId).query(String.class).optional();
    }

    private static @Nullable Instant instant(@Nullable Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
