package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.structure.GarbleReport;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * gata_run_garbled_words: the words of a run's garbled texts and the dictionary's suggestions.
 * Written like gata_run_spaced_clauses: every attempt of step 400 replaces the run's rows in one
 * transaction, with the rows as one JSON parameter.
 */
@Repository
public class GarbledWordRepository {

    public record RunRow(String word, int occurrences, List<Integer> elementIndexes, List<String> suggestions,
                         List<String> inDocument, boolean suggested) {
    }

    /**
     * A document's garble over its active run: the documents with most garbled words first are the
     * ones an OCR parse (a parse override) may read better.
     *
     * @param elements elements holding a garbled word
     */
    public record DocumentRow(UUID documentId, String document, UUID runId, long words, long occurrences,
                              long elements) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public GarbledWordRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional
    public int replace(UUID runId, List<GarbleReport.Word> words) {
        jdbc.sql("DELETE FROM gata_run_garbled_words WHERE ingestion_run_id = :runId").param("runId", runId).update();
        if (words.isEmpty()) {
            return 0;
        }
        List<Map<String, Object>> rows = new ArrayList<>(words.size());
        for (GarbleReport.Word w : words) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("word", w.word());
            m.put("occurrences", w.occurrences());
            m.put("element_indexes", w.elementIndexes());
            m.put("suggestions", w.suggestions());
            m.put("in_document", w.inDocument());
            m.put("suggested", w.suggested());
            rows.add(m);
        }
        return jdbc.sql("""
                        INSERT INTO gata_run_garbled_words (ingestion_run_id, word, occurrences, element_indexes,
                            suggestions, in_document, suggested)
                        SELECT :runId, r.word, r.occurrences,
                               ARRAY(SELECT e::integer FROM jsonb_array_elements_text(r.element_indexes) AS a(e)),
                               ARRAY(SELECT s FROM jsonb_array_elements_text(r.suggestions) WITH ORDINALITY AS a(s, n) ORDER BY n),
                               ARRAY(SELECT s FROM jsonb_array_elements_text(r.in_document) WITH ORDINALITY AS a(s, n) ORDER BY n),
                               r.suggested
                        FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS r(word text, occurrences integer,
                            element_indexes jsonb, suggestions jsonb, in_document jsonb, suggested boolean)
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

    /** The most frequent first. */
    public List<RunRow> forRun(UUID runId, int top) {
        return jdbc.sql("""
                        SELECT word, occurrences, element_indexes, suggestions, in_document, suggested
                        FROM gata_run_garbled_words WHERE ingestion_run_id = :runId
                        ORDER BY occurrences DESC, word
                        LIMIT :top
                        """)
                .param("runId", runId)
                .param("top", top)
                .query((rs, n) -> new RunRow(rs.getString("word"), rs.getInt("occurrences"),
                        integers(rs.getArray("element_indexes")), strings(rs.getArray("suggestions")),
                        strings(rs.getArray("in_document")), rs.getBoolean("suggested")))
                .list();
    }

    /** Documents of the project whose active run has garbled words, the most first. */
    public List<DocumentRow> documents(UUID projectId) {
        return jdbc.sql("""
                        SELECT d.id AS document_id, d.original_filename, g.ingestion_run_id,
                               count(*) AS words, sum(g.occurrences) AS occurrences,
                               (SELECT count(DISTINCT e) FROM gata_run_garbled_words g2
                                       CROSS JOIN LATERAL unnest(g2.element_indexes) AS u(e)
                                WHERE g2.ingestion_run_id = g.ingestion_run_id) AS elements
                        FROM gata_run_garbled_words g
                        JOIN gata_documents d ON d.active_run_id = g.ingestion_run_id
                        WHERE d.project_id = :projectId
                        GROUP BY d.id, d.original_filename, g.ingestion_run_id
                        ORDER BY sum(g.occurrences) DESC, d.original_filename
                        """)
                .param("projectId", projectId)
                .query((rs, n) -> new DocumentRow(rs.getObject("document_id", UUID.class),
                        rs.getString("original_filename"), rs.getObject("ingestion_run_id", UUID.class),
                        rs.getLong("words"), rs.getLong("occurrences"), rs.getLong("elements")))
                .list();
    }

    private static List<String> strings(@Nullable Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }

    private static List<Integer> integers(@Nullable Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((Integer[]) array.getArray());
    }
}
