package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.structure.AcronymHarvester;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * gata_run_terms: the acronyms a run's document defines. Written like gata_run_spaced_clauses: every
 * attempt of step 400 replaces the run's rows in one transaction, with the rows as one JSON parameter.
 */
@Repository
public class RunTermRepository {

    /** A run's term as stored; {@code source} is a code of {@link AcronymHarvester.Source}. */
    public record RunRow(String shortForm, String longForm, String source, int occurrences,
                         @Nullable Integer firstElementIndex) {
    }

    /**
     * A short form and one long form over a project's active runs.
     *
     * @param occurrences definitions over the documents
     * @param documents   documents that define it so
     */
    public record ProjectRow(String shortForm, String longForm, long occurrences, long documents) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public RunTermRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional
    public int replace(UUID runId, List<AcronymHarvester.Term> terms) {
        jdbc.sql("DELETE FROM gata_run_terms WHERE ingestion_run_id = :runId").param("runId", runId).update();
        if (terms.isEmpty()) {
            return 0;
        }
        List<Map<String, Object>> rows = new ArrayList<>(terms.size());
        for (AcronymHarvester.Term t : terms) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("short_form", t.shortForm());
            m.put("long_form", t.longForm());
            m.put("long_form_key", t.longFormKey());
            m.put("source", t.source().code());
            m.put("occurrences", t.occurrences());
            // A section title has no element: -1 in the structure, NULL in the table.
            m.put("first_element_index", t.firstElementIndex() < 0 ? null : t.firstElementIndex());
            rows.add(m);
        }
        return jdbc.sql("""
                        INSERT INTO gata_run_terms (ingestion_run_id, short_form, long_form, long_form_key, source,
                            occurrences, first_element_index)
                        SELECT :runId, r.short_form, r.long_form, r.long_form_key, r.source, r.occurrences,
                               r.first_element_index
                        FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS r(short_form text, long_form text,
                            long_form_key text, source text, occurrences integer, first_element_index integer)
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

    /** By short form, then the most frequent long form first. */
    public List<RunRow> forRun(UUID runId) {
        return jdbc.sql("""
                        SELECT short_form, long_form, source, occurrences, first_element_index
                        FROM gata_run_terms WHERE ingestion_run_id = :runId
                        ORDER BY short_form, occurrences DESC, long_form_key
                        """)
                .param("runId", runId)
                .query((rs, n) -> new RunRow(rs.getString("short_form"), rs.getString("long_form"),
                        rs.getString("source"), rs.getInt("occurrences"), element(rs)))
                .list();
    }

    /**
     * The project's glossary: each short form with each long form over the documents' active runs,
     * the long form as the most frequent printing. {@code q} matches either form, case ignored.
     */
    public List<ProjectRow> forProject(UUID projectId, @Nullable String q, int limit) {
        return jdbc.sql("""
                        SELECT t.short_form, mode() WITHIN GROUP (ORDER BY t.long_form) AS long_form,
                               sum(t.occurrences) AS occurrences, count(DISTINCT d.id) AS documents
                        FROM gata_run_terms t
                        JOIN gata_documents d ON d.active_run_id = t.ingestion_run_id
                        WHERE d.project_id = :projectId
                          AND (CAST(:q AS text) IS NULL OR t.short_form ILIKE :like OR t.long_form ILIKE :like)
                        GROUP BY t.short_form, t.long_form_key
                        ORDER BY t.short_form, sum(t.occurrences) DESC, t.long_form_key
                        LIMIT :limit
                        """)
                .param("projectId", projectId)
                .param("q", q)
                .param("like", q == null ? null : "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%")
                .param("limit", limit)
                .query((rs, n) -> new ProjectRow(rs.getString("short_form"), rs.getString("long_form"),
                        rs.getLong("occurrences"), rs.getLong("documents")))
                .list();
    }

    private static @Nullable Integer element(ResultSet rs) throws SQLException {
        int e = rs.getInt("first_element_index");
        return rs.wasNull() ? null : e;
    }
}
