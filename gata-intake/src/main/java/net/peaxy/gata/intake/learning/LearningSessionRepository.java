package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.ingestion.step.Step;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * gata_learning_sessions and gata_learning_samples.
 *
 * <p>Statuses, roles and reasons are bound by their codes and read back with {@code valueOf}. The
 * literals in the SQL below ({@code 'COLLECTING'}, {@code 'IMAGE'}, the open statuses) are the same
 * codes written out, because they are part of the statement text; the open statuses are those of
 * {@link LearningStatus#open()}, and the partial index {@code gata_learning_sessions_open_uk} names
 * the same three.
 *
 * <p>Step ids are bound from {@link Step}, never written as numbers.
 */
@Repository
public class LearningSessionRepository {

    private static final String COLUMNS = """
            id, project_id, kind, status, method, error, created, updated, analyzed_at, closed_at""";

    private static final String OPEN = "('COLLECTING', 'ANALYZING', 'PROPOSED')";

    private static final RowMapper<LearningSession> SESSION = (rs, n) -> new LearningSession(
            rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
            LearningSessionKind.valueOf(rs.getString("kind")), LearningStatus.valueOf(rs.getString("status")),
            ProposalMethod.valueOf(rs.getString("method")), rs.getString("error"),
            required(rs, "created"), required(rs, "updated"), instant(rs.getTimestamp("analyzed_at")),
            instant(rs.getTimestamp("closed_at")));

    private final JdbcClient jdbc;

    public LearningSessionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // -----------------------------------------------------------------------
    // Sessions
    // -----------------------------------------------------------------------

    /**
     * Opens a session in COLLECTING; empty when the project already has an open one. The partial
     * unique index decides, so two concurrent starts cannot both succeed.
     */
    public Optional<UUID> insertOpen(UUID projectId, LearningSessionKind kind, ProposalMethod method) {
        return jdbc.sql("""
                        INSERT INTO gata_learning_sessions (project_id, kind, status, method)
                        VALUES (:projectId, :kind, 'COLLECTING', :method)
                        ON CONFLICT (project_id) WHERE status IN %s DO NOTHING
                        RETURNING id
                        """.formatted(OPEN))
                .param("projectId", projectId).param("kind", kind.code()).param("method", method.code())
                .query(UUID.class)
                .optional();
    }

    public Optional<LearningSession> find(UUID sessionId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gata_learning_sessions WHERE id = :id")
                .param("id", sessionId).query(SESSION).optional();
    }

    /** Locks the session row, so two requests changing one session run one after the other. */
    public Optional<LearningSession> lock(UUID sessionId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gata_learning_sessions WHERE id = :id FOR UPDATE")
                .param("id", sessionId).query(SESSION).optional();
    }

    public Optional<LearningSession> findOpen(UUID projectId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gata_learning_sessions WHERE project_id = :projectId AND status IN "
                        + OPEN)
                .param("projectId", projectId).query(SESSION).optional();
    }

    /** The project's sessions, newest first. */
    public List<LearningSession> list(UUID projectId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gata_learning_sessions WHERE project_id = :projectId "
                        + "ORDER BY created DESC, id DESC")
                .param("projectId", projectId).query(SESSION).list();
    }

    /**
     * Moves a session from {@code from} to {@code to}; false when it was in another status. Closing
     * (APPLIED, CANCELLED) stamps {@code closed_at}, as the table's check requires. {@code error} is
     * written as given, so a successful step clears the last failure.
     */
    public boolean transition(UUID sessionId, LearningStatus from, LearningStatus to, @Nullable String error) {
        String closed = to.open() ? "" : ", closed_at = now()";
        return jdbc.sql("UPDATE gata_learning_sessions SET status = :to, error = :error" + closed
                        + " WHERE id = :id AND status = :from")
                .param("id", sessionId).param("from", from.code()).param("to", to.code()).param("error", error)
                .update() == 1;
    }

    // -----------------------------------------------------------------------
    // Samples
    // -----------------------------------------------------------------------

    /**
     * Makes a document a sample with its newest run. A document that already is one is pointed at
     * its newest run, and its group and role go, since its content may have changed; analysis sets
     * them again. A run without a parsing step (an image) is excluded as IMAGE at once, since it has
     * no headings to learn from.
     *
     * @param include whether a person's exclusion ends: true when a person adds the document, false
     *                when an upload does, so uploading a file again does not undo an exclusion
     */
    public void addSample(UUID sessionId, UUID documentId, boolean include) {
        jdbc.sql("""
                        INSERT INTO gata_learning_samples (session_id, document_id, run_id, excluded_reason)
                        SELECT :sessionId, :documentId, r.id,
                               CASE WHEN r.id IS NOT NULL AND NOT (:mineru = ANY (r.steps) OR :authored = ANY (r.steps))
                                    THEN 'IMAGE' END
                        FROM (SELECT 1) one
                        LEFT JOIN LATERAL (
                            SELECT r.id, r.steps
                            FROM gata_ingestion_runs r
                            JOIN gata_document_versions v ON v.id = r.version_id
                            WHERE v.document_id = :documentId
                            ORDER BY r.created DESC, r.id DESC
                            LIMIT 1
                        ) r ON true
                        ON CONFLICT (session_id, document_id) DO UPDATE
                        SET run_id = EXCLUDED.run_id,
                            excluded_reason = CASE
                                WHEN gata_learning_samples.excluded_reason = 'EXCLUDED_BY_USER' AND NOT :include
                                    THEN gata_learning_samples.excluded_reason
                                ELSE EXCLUDED.excluded_reason
                            END,
                            group_no = NULL,
                            role = NULL
                        """)
                .param("sessionId", sessionId).param("documentId", documentId).param("include", include)
                .param("mineru", Step.PARSE_MINERU.id()).param("authored", Step.PARSE_AUTHORED.id())
                .update();
    }

    /**
     * The session's samples in the order they were added, each with its state: EXCLUDED when it has
     * an exclusion reason; FAILED when its run is gone or failed before parsing finished; PARSED once
     * a parsing step is done (the run waits at the hold point or has gone further); WAITING otherwise.
     */
    public List<LearningSample> samples(UUID sessionId) {
        return jdbc.sql("""
                        SELECT s.document_id, d.original_filename, s.run_id, s.role, s.group_no, s.excluded_reason,
                               s.added,
                               CASE
                                   WHEN s.excluded_reason IS NOT NULL THEN 'EXCLUDED'
                                   WHEN r.id IS NULL THEN 'FAILED'
                                   WHEN r.current_step > greatest(:mineru, :authored)
                                        OR (r.current_step IN (:mineru, :authored) AND r.step_status = 'DONE')
                                       THEN 'PARSED'
                                   WHEN r.step_status = 'FAILED' THEN 'FAILED'
                                   ELSE 'WAITING'
                               END AS state
                        FROM gata_learning_samples s
                        JOIN gata_documents d ON d.id = s.document_id
                        LEFT JOIN gata_ingestion_runs r ON r.id = s.run_id
                        WHERE s.session_id = :sessionId
                        ORDER BY s.added, s.document_id
                        """)
                .param("sessionId", sessionId)
                .param("mineru", Step.PARSE_MINERU.id()).param("authored", Step.PARSE_AUTHORED.id())
                .query((rs, n) -> new LearningSample(rs.getObject("document_id", UUID.class),
                        rs.getString("original_filename"), rs.getObject("run_id", UUID.class),
                        SampleState.valueOf(rs.getString("state")), coded(rs.getString("role"), SampleRole.class),
                        rs.getObject("group_no", Integer.class),
                        coded(rs.getString("excluded_reason"), SampleExclusion.class), required(rs, "added")))
                .list();
    }

    /**
     * Leaves a sample out of analysis, keeping it in the record. Its group and role go, as the
     * table's check requires. False when the document is not a sample of the session.
     */
    public boolean exclude(UUID sessionId, UUID documentId, SampleExclusion reason) {
        return jdbc.sql("""
                        UPDATE gata_learning_samples
                        SET excluded_reason = :reason, group_no = NULL, role = NULL
                        WHERE session_id = :sessionId AND document_id = :documentId
                        """)
                .param("sessionId", sessionId).param("documentId", documentId).param("reason", reason.code())
                .update() == 1;
    }

    /** Of the given documents, those that are not documents of the project. */
    public List<UUID> notInProject(UUID projectId, Collection<UUID> documentIds) {
        if (documentIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT id FROM unnest(CAST(:ids AS uuid[])) AS ids (id)
                        WHERE NOT EXISTS (SELECT 1 FROM gata_documents d WHERE d.id = ids.id AND d.project_id = :projectId)
                        ORDER BY id
                        """)
                .param("ids", documentIds.toArray(UUID[]::new)).param("projectId", projectId)
                .query(UUID.class).list();
    }

    private static <E extends Enum<E>> @Nullable E coded(@Nullable String code, Class<E> type) {
        return code == null ? null : Enum.valueOf(type, code);
    }

    private static Instant required(ResultSet rs, String column) throws SQLException {
        return rs.getTimestamp(column).toInstant();
    }

    private static @Nullable Instant instant(@Nullable Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
