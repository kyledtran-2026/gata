package net.peaxy.gata.intake.ingestion;

import net.peaxy.gata.intake.ingestion.model.DocType;
import net.peaxy.gata.intake.ingestion.model.DocumentRow;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.ingestion.model.RunRow;
import net.peaxy.gata.intake.ingestion.model.RunStatus;
import net.peaxy.gata.intake.ingestion.model.StepStatus;
import net.peaxy.gata.intake.ingestion.model.VersionRow;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * SQL for documents, versions, and runs. Plain SQL with JdbcClient rather than JPA, because this
 * code depends on row locks, ON CONFLICT, RETURNING, and database-generated ids. It shares the JPA
 * transaction manager, so it joins the same transactions as the JPA repositories.
 */
@Repository
public class IngestionRepository {

    private final JdbcClient jdbc;

    public IngestionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- lookups

    /** The project and its customer, if neither is soft deleted. */
    public Optional<ProjectRef> findActiveProject(UUID projectId) {
        return jdbc.sql("""
                        SELECT p.id, c.id AS customer_id, c.object_name AS customer_object_name, p.object_name
                        FROM gata_projects p
                        JOIN gata_customers c ON c.id = p.customer_id
                        WHERE p.id = :projectId AND p.deleted_at IS NULL AND c.deleted_at IS NULL
                        """)
                .param("projectId", projectId)
                .query((rs, n) -> new ProjectRef(rs.getObject("id", UUID.class), rs.getObject("customer_id", UUID.class),
                        rs.getString("customer_object_name"), rs.getString("object_name")))
                .optional();
    }

    public Optional<DocType> findDocType(String ext) {
        return jdbc.sql("""
                        SELECT d.id, d.content_types, (m.ext IS NOT NULL) AS has_steps
                        FROM gata_doctypes d
                        LEFT JOIN gata_map_ingestion_steps m ON m.ext = d.id
                        WHERE d.id = :ext
                        """)
                .param("ext", ext)
                .query((rs, n) -> new DocType(rs.getString("id"), stringList(rs.getArray("content_types")), rs.getBoolean("has_steps")))
                .optional();
    }

    // ---------------------------------------------------------------- documents

    /** Object names already used in the project that start with {@code base} (may include extra matches). */
    public Set<String> objectNamesLike(UUID projectId, String base) {
        return new HashSet<>(jdbc.sql("""
                        SELECT object_name FROM gata_documents
                        WHERE project_id = :projectId AND object_name LIKE :pattern
                        """)
                .param("projectId", projectId)
                .param("pattern", base + "%")
                .query(String.class)
                .list());
    }

    /** Inserts the document unless one with the same filename (case-insensitive) exists in the project. */
    public void insertDocumentIfAbsent(UUID projectId, String originalFilename, String ext, String objectName) {
        jdbc.sql("""
                        INSERT INTO gata_documents (project_id, original_filename, file_ext, object_name)
                        VALUES (:projectId, :filename, :ext, :objectName)
                        ON CONFLICT (project_id, lower(original_filename)) DO NOTHING
                        """)
                .param("projectId", projectId)
                .param("filename", originalFilename)
                .param("ext", ext)
                .param("objectName", objectName)
                .update();
    }

    /** Locks the document row until the transaction ends, so concurrent uploads of it run one at a time. */
    public Optional<DocumentRow> lockDocument(UUID projectId, String originalFilename) {
        return jdbc.sql("""
                        SELECT id, project_id, original_filename, file_ext, object_name, active_run_id
                        FROM gata_documents
                        WHERE project_id = :projectId AND lower(original_filename) = lower(:filename)
                        FOR UPDATE
                        """)
                .param("projectId", projectId)
                .param("filename", originalFilename)
                .query(DOCUMENT)
                .optional();
    }

    // ---------------------------------------------------------------- versions and runs

    public Optional<VersionRow> latestVersion(UUID documentId) {
        return jdbc.sql("""
                        SELECT id, document_id, version_no, sha256, size_bytes, content_type, source_key
                        FROM gata_document_versions
                        WHERE document_id = :documentId
                        ORDER BY version_no DESC
                        LIMIT 1
                        """)
                .param("documentId", documentId)
                .query(VERSION)
                .optional();
    }

    public Optional<RunRow> latestRun(UUID versionId) {
        return jdbc.sql("""
                        SELECT id, version_id, run_no, current_step, step_status, object_prefix
                        FROM gata_ingestion_runs
                        WHERE version_id = :versionId
                        ORDER BY run_no DESC
                        LIMIT 1
                        """)
                .param("versionId", versionId)
                .query(RUN)
                .optional();
    }

    public VersionRow insertVersion(UUID documentId, int versionNo, String sha256, long sizeBytes,
                                    String contentType, String sourceKey) {
        return jdbc.sql("""
                        INSERT INTO gata_document_versions (document_id, version_no, sha256, size_bytes, content_type, source_key)
                        VALUES (:documentId, :versionNo, :sha256, :sizeBytes, :contentType, :sourceKey)
                        RETURNING id, document_id, version_no, sha256, size_bytes, content_type, source_key
                        """)
                .param("documentId", documentId)
                .param("versionNo", versionNo)
                .param("sha256", sha256)
                .param("sizeBytes", sizeBytes)
                .param("contentType", contentType)
                .param("sourceKey", sourceKey)
                .query(VERSION)
                .single();
    }

    /**
     * Creates a run at step 10 (upload) with status DONE, so the worker picks it up next. The step
     * list and the project's hold point are copied inside the INSERT, so they are the values at
     * this moment; changing either later does not affect the run.
     */
    public RunRow insertRun(UUID versionId, int runNo, String ext, String objectPrefix) {
        return jdbc.sql("""
                        INSERT INTO gata_ingestion_runs (version_id, run_no, steps, current_step, step_status, object_prefix,
                                                         hold_after_step)
                        SELECT :versionId, :runNo, m.steps, 10, 'DONE', :objectPrefix,
                               (SELECT s.hold_after_step
                                FROM gata_document_versions v
                                JOIN gata_documents d ON d.id = v.document_id
                                JOIN gata_project_ingestion_settings s ON s.project_id = d.project_id
                                WHERE v.id = :versionId)
                        FROM gata_map_ingestion_steps m
                        WHERE m.ext = :ext
                        RETURNING id, version_id, run_no, current_step, step_status, object_prefix
                        """)
                .param("versionId", versionId)
                .param("runNo", runNo)
                .param("ext", ext)
                .param("objectPrefix", objectPrefix)
                .query(RUN)
                .single();
    }

    /** Sets a FAILED run back to PENDING at its current step. Returns false if the run is not FAILED. */
    public boolean retrigger(UUID runId) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET step_status = 'PENDING', attempts = 0, next_attempt_at = now(), error = NULL
                        WHERE id = :runId AND step_status = 'FAILED'
                        """)
                .param("runId", runId)
                .update() == 1;
    }

    /** Removes the run's hold point, so the worker continues it. Returns false if the run had none. */
    public boolean releaseRun(UUID runId) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET hold_after_step = NULL
                        WHERE id = :runId AND hold_after_step IS NOT NULL
                        """)
                .param("runId", runId)
                .update() == 1;
    }

    /**
     * Removes the hold point of every run in the project, held or still on its way to the hold
     * point. Returns the number of runs released.
     */
    public int releaseProject(UUID projectId) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs r
                        SET hold_after_step = NULL
                        FROM gata_document_versions v
                        JOIN gata_documents d ON d.id = v.document_id
                        WHERE r.version_id = v.id
                          AND d.project_id = :projectId
                          AND r.hold_after_step IS NOT NULL
                        """)
                .param("projectId", projectId)
                .update();
    }

    public Optional<RunStatus> findRunStatus(UUID runId) {
        List<RunStatus.StepAttempt> attempts = jdbc.sql("""
                        SELECT step, attempt, status, worker_id, started_at, finished_at, error
                        FROM gata_ingestion_step_log
                        WHERE run_id = :runId
                        ORDER BY started_at
                        """)
                .param("runId", runId)
                .query((rs, n) -> new RunStatus.StepAttempt(rs.getInt("step"), rs.getInt("attempt"), rs.getString("status"),
                        rs.getString("worker_id"), instant(rs, "started_at"), instant(rs, "finished_at"), rs.getString("error")))
                .list();
        return jdbc.sql("""
                        SELECT run_id, document_id, original_filename, version_no, run_no, current_step, current_step_code,
                               step_status, attempts, error, is_active, run_created, run_updated, completed_at
                        FROM v_gata_ingestion_details
                        WHERE run_id = :runId
                        """)
                .param("runId", runId)
                .query((rs, n) -> new RunStatus(rs.getObject("run_id", UUID.class), rs.getObject("document_id", UUID.class),
                        rs.getString("original_filename"), rs.getInt("version_no"), rs.getInt("run_no"),
                        rs.getInt("current_step"), rs.getString("current_step_code"),
                        StepStatus.valueOf(rs.getString("step_status")), rs.getInt("attempts"), rs.getString("error"),
                        rs.getBoolean("is_active"), instant(rs, "run_created"), instant(rs, "run_updated"),
                        instant(rs, "completed_at"), attempts))
                .optional();
    }

    // ---------------------------------------------------------------- mapping

    private static final RowMapper<DocumentRow> DOCUMENT = (rs, n) -> new DocumentRow(
            rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class), rs.getString("original_filename"),
            rs.getString("file_ext"), rs.getString("object_name"), rs.getObject("active_run_id", UUID.class));

    private static final RowMapper<VersionRow> VERSION = (rs, n) -> new VersionRow(
            rs.getObject("id", UUID.class), rs.getObject("document_id", UUID.class), rs.getInt("version_no"),
            rs.getString("sha256"), rs.getLong("size_bytes"), rs.getString("content_type"), rs.getString("source_key"));

    private static final RowMapper<RunRow> RUN = (rs, n) -> new RunRow(
            rs.getObject("id", UUID.class), rs.getObject("version_id", UUID.class), rs.getInt("run_no"),
            rs.getInt("current_step"), StepStatus.valueOf(rs.getString("step_status")), rs.getString("object_prefix"));

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static List<String> stringList(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
