package net.peaxy.gata.intake.chunking;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * gata_spacing_decisions, and the stored clauses of a project's active runs that still need a
 * reading.
 *
 * <p>Keys are computed in Java ({@code LetterSpacing.clauseKey}) rather than in SQL, so the step
 * that applies a decision and the request that stores it agree on whitespace exactly; the open
 * clauses of a project number in the hundreds, so reading them all is cheap.
 */
@Repository
public class SpacingDecisionRepository {

    /**
     * A stored clause that no reading of the dictionary settled, with the clauses beside it in the
     * same element (as repaired), which the model sees as context.
     */
    public record OpenClause(String original, String outcome, String before, String after) {
    }

    public record DecisionRow(UUID id, String clauseKey, String reading, String source, @Nullable String model,
                              @Nullable String promptVersion, OffsetDateTime created, OffsetDateTime updated) {
    }

    private final JdbcClient jdbc;

    public SpacingDecisionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The readings that apply to a document: its project's, by clause key. */
    public Map<String, String> forDocument(UUID documentId) {
        Map<String, String> out = new HashMap<>();
        jdbc.sql("""
                        SELECT s.clause_key, s.reading
                        FROM gata_spacing_decisions s
                        JOIN gata_documents d ON d.project_id = s.project_id
                        WHERE d.id = :documentId
                        """)
                .param("documentId", documentId)
                .query(rs -> {
                    out.put(rs.getString("clause_key"), rs.getString("reading"));
                });
        return out;
    }

    /** The project's decided keys. */
    public Set<String> keys(UUID projectId) {
        return new HashSet<>(jdbc.sql("SELECT clause_key FROM gata_spacing_decisions WHERE project_id = :projectId")
                .param("projectId", projectId).query(String.class).list());
    }

    /**
     * UNRESOLVED and AMBIGUOUS clauses of the project's documents' active runs, in document order,
     * each with the repaired text of the stored clauses before and after it in the same element.
     * Clauses that needed nothing are not stored, so a neighbour may be missing; the context is then
     * empty on that side.
     */
    public List<OpenClause> open(UUID projectId, int limit) {
        return jdbc.sql("""
                        SELECT c.original, c.outcome,
                               coalesce(p.repaired, '') AS before, coalesce(n.repaired, '') AS after
                        FROM gata_run_spaced_clauses c
                        JOIN gata_documents d ON d.active_run_id = c.ingestion_run_id
                        LEFT JOIN gata_run_spaced_clauses p
                               ON p.ingestion_run_id = c.ingestion_run_id AND p.clause_no = c.clause_no - 1
                              AND p.element_index IS NOT DISTINCT FROM c.element_index
                        LEFT JOIN gata_run_spaced_clauses n
                               ON n.ingestion_run_id = c.ingestion_run_id AND n.clause_no = c.clause_no + 1
                              AND n.element_index IS NOT DISTINCT FROM c.element_index
                        WHERE d.project_id = :projectId AND c.outcome IN ('UNRESOLVED', 'AMBIGUOUS')
                        ORDER BY d.original_filename, d.id, c.clause_no
                        LIMIT :limit
                        """)
                .param("projectId", projectId)
                .param("limit", limit)
                .query((rs, n) -> new OpenClause(rs.getString("original"), rs.getString("outcome"),
                        rs.getString("before"), rs.getString("after")))
                .list();
    }

    /** A model's reading; a reading already stored (a reviewer's above all) is left alone. */
    public boolean insertModel(UUID projectId, String clauseKey, String reading, String model, String promptVersion) {
        return jdbc.sql("""
                        INSERT INTO gata_spacing_decisions (project_id, clause_key, reading, source, model, prompt_version)
                        VALUES (:projectId, :clauseKey, :reading, 'MODEL', :model, :promptVersion)
                        ON CONFLICT (project_id, clause_key) DO NOTHING
                        """)
                .param("projectId", projectId)
                .param("clauseKey", clauseKey)
                .param("reading", reading)
                .param("model", model)
                .param("promptVersion", promptVersion)
                .update() == 1;
    }

    /** A reviewer's reading, replacing any other. */
    public DecisionRow upsertReviewer(UUID projectId, String clauseKey, String reading) {
        return jdbc.sql("""
                        INSERT INTO gata_spacing_decisions (project_id, clause_key, reading, source)
                        VALUES (:projectId, :clauseKey, :reading, 'REVIEWER')
                        ON CONFLICT (project_id, clause_key) DO UPDATE
                            SET reading = excluded.reading, source = 'REVIEWER', model = NULL, prompt_version = NULL
                        RETURNING id, clause_key, reading, source, model, prompt_version, created, updated
                        """)
                .param("projectId", projectId)
                .param("clauseKey", clauseKey)
                .param("reading", reading)
                .query(SpacingDecisionRepository::decision)
                .single();
    }

    /** Newest first. */
    public List<DecisionRow> forProject(UUID projectId, @Nullable String source, int limit) {
        return jdbc.sql("""
                        SELECT id, clause_key, reading, source, model, prompt_version, created, updated
                        FROM gata_spacing_decisions
                        WHERE project_id = :projectId AND (CAST(:source AS text) IS NULL OR source = :source)
                        ORDER BY updated DESC, id
                        LIMIT :limit
                        """)
                .param("projectId", projectId)
                .param("source", source)
                .param("limit", limit)
                .query(SpacingDecisionRepository::decision)
                .list();
    }

    /** Every reading of the project, for the word candidates. */
    public List<String> readings(UUID projectId) {
        return jdbc.sql("SELECT reading FROM gata_spacing_decisions WHERE project_id = :projectId")
                .param("projectId", projectId).query(String.class).list();
    }

    /** The project's words (gata_project_words), lower case. */
    public Set<String> projectWords(UUID projectId) {
        return new HashSet<>(jdbc.sql("SELECT word FROM gata_project_words WHERE project_id = :projectId")
                .param("projectId", projectId).query(String.class).list());
    }

    public boolean delete(UUID projectId, UUID id) {
        return jdbc.sql("DELETE FROM gata_spacing_decisions WHERE project_id = :projectId AND id = :id")
                .param("projectId", projectId).param("id", id).update() == 1;
    }

    public Optional<DecisionRow> find(UUID projectId, String clauseKey) {
        return jdbc.sql("""
                        SELECT id, clause_key, reading, source, model, prompt_version, created, updated
                        FROM gata_spacing_decisions WHERE project_id = :projectId AND clause_key = :clauseKey
                        """)
                .param("projectId", projectId).param("clauseKey", clauseKey)
                .query(SpacingDecisionRepository::decision).optional();
    }

    private static DecisionRow decision(ResultSet rs, int n) throws SQLException {
        return new DecisionRow(rs.getObject("id", UUID.class), rs.getString("clause_key"), rs.getString("reading"),
                rs.getString("source"), rs.getString("model"), rs.getString("prompt_version"),
                rs.getObject("created", OffsetDateTime.class), rs.getObject("updated", OffsetDateTime.class));
    }
}
