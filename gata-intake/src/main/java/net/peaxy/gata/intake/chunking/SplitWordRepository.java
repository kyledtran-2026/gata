package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.structure.SplitWord;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Array;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * gata_run_split_words: the hyphenated forms of a run's document and what step 400 did with them.
 *
 * <p>Written like gata_chunks: every attempt of step 400 replaces the run's rows in one transaction,
 * with the rows as one JSON parameter.
 */
@Repository
public class SplitWordRepository {

    /** A run's form as stored; decision and rule are the codes of {@link SplitWord.Decision} and {@link SplitWord.Rule}. */
    public record RunRow(String form, String joined, String decision, String rule, int occurrences, int joinedCount,
                         List<Integer> elementIndexes) {
    }

    /**
     * A form over the active runs of a project's documents.
     *
     * @param decisions the decisions taken for it, which differ between documents when their
     *                  vocabularies differ
     * @param documents documents whose active run has the form
     * @param decided   the project's decision (gata_split_word_decisions), applied at the next run of
     *                  step 400; null when the rules decide
     * @param decidedBy MODEL or REVIEWER; null with {@code decided}
     */
    public record ProjectRow(String formKey, String form, String joined, List<String> decisions, List<String> rules,
                             long occurrences, long joinedCount, long documents, @Nullable String decided,
                             @Nullable String decidedBy) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public SplitWordRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional
    public int replace(UUID runId, List<SplitWord> words) {
        jdbc.sql("DELETE FROM gata_run_split_words WHERE ingestion_run_id = :runId").param("runId", runId).update();
        if (words.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                        INSERT INTO gata_run_split_words (ingestion_run_id, form_key, form, joined, decision, rule,
                            occurrences, joined_count, element_indexes)
                        SELECT :runId, r.form_key, r.form, r.joined, r.decision, r.rule, r.occurrences, r.joined_count,
                               ARRAY(SELECT e::integer FROM jsonb_array_elements_text(r.element_indexes)
                                     WITH ORDINALITY AS a(e, n) ORDER BY n)
                        FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS r(form_key text, form text, joined text,
                            decision text, rule text, occurrences integer, joined_count integer, element_indexes jsonb)
                        """)
                .param("runId", runId)
                .param("rows", json.writeValueAsString(words.stream().map(SplitWordRepository::row).toList()))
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

    /** Most frequent first. */
    public List<RunRow> forRun(UUID runId, @Nullable String decision) {
        return jdbc.sql("""
                        SELECT form, joined, decision, rule, occurrences, joined_count, element_indexes
                        FROM gata_run_split_words
                        WHERE ingestion_run_id = :runId
                          AND (CAST(:decision AS text) IS NULL OR decision = :decision)
                        ORDER BY occurrences DESC, form_key
                        """)
                .param("runId", runId)
                .param("decision", decision)
                .query((rs, n) -> new RunRow(rs.getString("form"), rs.getString("joined"), rs.getString("decision"),
                        rs.getString("rule"), rs.getInt("occurrences"), rs.getInt("joined_count"),
                        integers(rs.getArray("element_indexes"))))
                .list();
    }

    /**
     * Forms over the active runs of a project, most frequent first. With a decision, only forms that
     * at least one document decided that way; UNDECIDED lists the forms the chat model or a reviewer
     * can decide for the project.
     */
    public List<ProjectRow> forProject(UUID projectId, @Nullable String decision, int limit) {
        return jdbc.sql("""
                        SELECT w.form_key, min(w.form) AS form, min(w.joined) AS joined,
                               array_agg(DISTINCT w.decision ORDER BY w.decision) AS decisions,
                               array_agg(DISTINCT w.rule ORDER BY w.rule) AS rules,
                               sum(w.occurrences) AS occurrences, sum(w.joined_count) AS joined_count,
                               count(*) AS documents, min(s.decision) AS decided, min(s.source) AS decided_by
                        FROM gata_run_split_words w
                        JOIN gata_documents d ON d.active_run_id = w.ingestion_run_id
                        LEFT JOIN gata_split_word_decisions s ON s.project_id = d.project_id AND s.form_key = w.form_key
                        WHERE d.project_id = :projectId
                        GROUP BY w.form_key
                        HAVING CAST(:decision AS text) IS NULL OR bool_or(w.decision = :decision)
                        ORDER BY sum(w.occurrences) DESC, w.form_key
                        LIMIT :limit
                        """)
                .param("projectId", projectId)
                .param("decision", decision)
                .param("limit", limit)
                .query((rs, n) -> new ProjectRow(rs.getString("form_key"), rs.getString("form"), rs.getString("joined"),
                        strings(rs.getArray("decisions")), strings(rs.getArray("rules")), rs.getLong("occurrences"),
                        rs.getLong("joined_count"), rs.getLong("documents"), rs.getString("decided"),
                        rs.getString("decided_by")))
                .list();
    }

    private static Map<String, Object> row(SplitWord w) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("form_key", w.key());
        m.put("form", w.form());
        m.put("joined", w.joined());
        m.put("decision", w.decision().code());
        m.put("rule", w.rule().code());
        m.put("occurrences", w.occurrences());
        m.put("joined_count", w.joinedCount());
        m.put("element_indexes", w.elementIndexes());
        return m;
    }

    private static List<Integer> integers(@Nullable Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((Integer[]) array.getArray());
    }

    private static List<String> strings(@Nullable Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
