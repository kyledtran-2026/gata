package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.structure.SpacedClause;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * gata_run_spaced_clauses: the letter-spaced clauses of a run's document and what step 400 did with
 * them.
 *
 * <p>Written like gata_run_split_words: every attempt of step 400 replaces the run's rows in one
 * transaction, with the rows as one JSON parameter.
 */
@Repository
public class SpacedClauseRepository {

    /** A run's clause as stored; {@code outcome} is a code of {@link SpacedClause.Outcome}. */
    public record RunRow(int clauseNo, @Nullable Integer elementIndex, String outcome, String original,
                         String repaired, List<String> spans, List<String> fragments) {
    }

    /** A clause of a document's active run. */
    public record ProjectRow(UUID documentId, String document, UUID runId, int clauseNo,
                             @Nullable Integer elementIndex, String outcome, String original,
                             String repaired, List<String> spans, List<String> fragments) {
    }

    /**
     * A piece of unresolved clauses over a project's active runs, lower case.
     *
     * @param clauses   unresolved clauses holding it
     * @param documents documents holding such a clause
     * @param sample    one of those clauses, as printed
     */
    public record FragmentRow(String fragment, long clauses, long documents, String sample) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public SpacedClauseRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional
    public int replace(UUID runId, List<SpacedClause> clauses) {
        jdbc.sql("DELETE FROM gata_run_spaced_clauses WHERE ingestion_run_id = :runId").param("runId", runId).update();
        if (clauses.isEmpty()) {
            return 0;
        }
        List<Map<String, Object>> rows = new ArrayList<>(clauses.size());
        for (int i = 0; i < clauses.size(); i++) {
            rows.add(row(i + 1, clauses.get(i)));
        }
        return jdbc.sql("""
                        INSERT INTO gata_run_spaced_clauses (ingestion_run_id, clause_no, element_index, outcome,
                            original, repaired, spans, fragments)
                        SELECT :runId, r.clause_no, r.element_index, r.outcome, r.original, r.repaired,
                               ARRAY(SELECT s FROM jsonb_array_elements_text(r.spans) WITH ORDINALITY AS a(s, n) ORDER BY n),
                               ARRAY(SELECT f FROM jsonb_array_elements_text(r.fragments) WITH ORDINALITY AS a(f, n) ORDER BY n)
                        FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS r(clause_no integer, element_index integer,
                            outcome text, original text, repaired text, spans jsonb, fragments jsonb)
                        """)
                .param("runId", runId)
                .param("rows", json.writeValueAsString(rows))
                .update();
    }

    public boolean runExists(UUID runId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM gata_ingestion_runs WHERE id = :id)")
                .param("id", runId).query(Boolean.class).single();
    }

    public boolean projectActive(UUID projectId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM gata_projects WHERE id = :id AND deleted_at IS NULL)")
                .param("id", projectId).query(Boolean.class).single();
    }

    /** In document order. */
    public List<RunRow> forRun(UUID runId, @Nullable String outcome, int limit) {
        return jdbc.sql("""
                        SELECT clause_no, element_index, outcome, original, repaired, spans, fragments
                        FROM gata_run_spaced_clauses
                        WHERE ingestion_run_id = :runId
                          AND (CAST(:outcome AS text) IS NULL OR outcome = :outcome)
                        ORDER BY clause_no
                        LIMIT :limit
                        """)
                .param("runId", runId)
                .param("outcome", outcome)
                .param("limit", limit)
                .query((rs, n) -> new RunRow(rs.getInt("clause_no"), element(rs), rs.getString("outcome"),
                        rs.getString("original"), rs.getString("repaired"), strings(rs.getArray("spans")),
                        strings(rs.getArray("fragments"))))
                .list();
    }

    /** Clauses of the project's documents' active runs, by document name and then in document order. */
    public List<ProjectRow> forProject(UUID projectId, @Nullable String outcome, int limit) {
        return jdbc.sql("""
                        SELECT d.id AS document_id, d.original_filename, c.ingestion_run_id, c.clause_no,
                               c.element_index, c.outcome, c.original, c.repaired, c.spans, c.fragments
                        FROM gata_run_spaced_clauses c
                        JOIN gata_documents d ON d.active_run_id = c.ingestion_run_id
                        WHERE d.project_id = :projectId
                          AND (CAST(:outcome AS text) IS NULL OR c.outcome = :outcome)
                        ORDER BY d.original_filename, d.id, c.clause_no
                        LIMIT :limit
                        """)
                .param("projectId", projectId)
                .param("outcome", outcome)
                .param("limit", limit)
                .query((rs, n) -> new ProjectRow(rs.getObject("document_id", UUID.class),
                        rs.getString("original_filename"), rs.getObject("ingestion_run_id", UUID.class),
                        rs.getInt("clause_no"), element(rs), rs.getString("outcome"), rs.getString("original"),
                        rs.getString("repaired"), strings(rs.getArray("spans")), strings(rs.getArray("fragments"))))
                .list();
    }

    /**
     * The pieces of unresolved clauses over the project's active runs, most clauses first: the list
     * a reviewer reads to find names and terms for the project's words.
     */
    public List<FragmentRow> fragments(UUID projectId, int limit) {
        return jdbc.sql("""
                        SELECT lower(f.fragment) AS fragment, count(*) AS clauses,
                               count(DISTINCT d.id) AS documents, min(c.original) AS sample
                        FROM gata_run_spaced_clauses c
                        JOIN gata_documents d ON d.active_run_id = c.ingestion_run_id
                        CROSS JOIN LATERAL unnest(c.fragments) AS f(fragment)
                        WHERE d.project_id = :projectId AND c.outcome = 'UNRESOLVED'
                        GROUP BY lower(f.fragment)
                        ORDER BY count(*) DESC, lower(f.fragment)
                        LIMIT :limit
                        """)
                .param("projectId", projectId)
                .param("limit", limit)
                .query((rs, n) -> new FragmentRow(rs.getString("fragment"), rs.getLong("clauses"),
                        rs.getLong("documents"), rs.getString("sample")))
                .list();
    }

    private static Map<String, Object> row(int clauseNo, SpacedClause c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("clause_no", clauseNo);
        // A section title has no element: -1 in the structure, NULL in the table.
        m.put("element_index", c.elementIndex() < 0 ? null : c.elementIndex());
        m.put("outcome", c.outcome().code());
        m.put("original", c.original());
        m.put("repaired", c.repaired());
        m.put("spans", c.spans());
        m.put("fragments", c.fragments());
        return m;
    }

    private static @Nullable Integer element(ResultSet rs) throws SQLException {
        int e = rs.getInt("element_index");
        return rs.wasNull() ? null : e;
    }

    private static List<String> strings(@Nullable Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
