package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.extraction.structure.SplitWord;
import net.peaxy.gata.intake.extraction.structure.SplitWordDecision;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * gata_split_word_decisions, and the evidence the chat model is shown.
 *
 * <p>The source literals in the SQL below ({@code 'MODEL'}, {@code 'REVIEWER'}) are the codes of
 * {@link Source} written out, because they are part of the statement text rather than parameters.
 */
@Repository
public class SplitWordDecisionRepository {

    /** Who decided a form (gata_split_word_decisions.source). */
    @Catalogued(name = "decisionSource", description = "Who made a project's decision on a hyphenated word form.",
            columns = "gata_split_word_decisions.source")
    public enum Source implements CodedValue {

        MODEL("Chat model",
                "The chat model decided the form; a reviewer's decision replaces it."),
        REVIEWER("Reviewer",
                "Set through the API; never replaced by a model answer.");

        private final String label;
        private final String description;

        Source(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    public record DecisionRow(String formKey, String form, String joined, SplitWordDecision decision, Source source,
                              @Nullable String model, @Nullable String promptVersion, Instant decidedAt) {
    }

    /** A form some active run left UNDECIDED and the project has no decision for, summed over documents. */
    public record OpenForm(String formKey, String form, String joined, long occurrences, long joinedCount) {
    }

    private final JdbcClient jdbc;

    public SplitWordDecisionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The decisions step 400 applies to a document: its project's, by form key, as the decision
     * {@code TextRepair} applies (JOIN or KEEP; never UNDECIDED).
     */
    public Map<String, SplitWord.Decision> forDocument(UUID documentId) {
        Map<String, SplitWord.Decision> out = new HashMap<>();
        jdbc.sql("""
                        SELECT s.form_key, s.decision
                        FROM gata_split_word_decisions s
                        JOIN gata_documents d ON d.project_id = s.project_id
                        WHERE d.id = :documentId
                        """)
                .param("documentId", documentId)
                .query((rs, n) -> Map.entry(rs.getString("form_key"),
                        SplitWordDecision.valueOf(rs.getString("decision")).decision()))
                .list()
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    public List<DecisionRow> forProject(UUID projectId) {
        return jdbc.sql("""
                        SELECT form_key, form, joined, decision, source, model, prompt_version, decided_at
                        FROM gata_split_word_decisions
                        WHERE project_id = :projectId
                        ORDER BY form_key
                        """)
                .param("projectId", projectId)
                .query((rs, n) -> new DecisionRow(rs.getString("form_key"), rs.getString("form"), rs.getString("joined"),
                        SplitWordDecision.valueOf(rs.getString("decision")), Source.valueOf(rs.getString("source")),
                        rs.getString("model"), rs.getString("prompt_version"),
                        rs.getObject("decided_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    /** Most printed first, so a limited request decides the forms that matter most. */
    public List<OpenForm> open(UUID projectId, int limit) {
        return jdbc.sql("""
                        SELECT w.form_key, min(w.form) AS form, min(w.joined) AS joined,
                               sum(w.occurrences) AS occurrences, sum(w.joined_count) AS joined_count
                        FROM gata_run_split_words w
                        JOIN gata_documents d ON d.active_run_id = w.ingestion_run_id
                        WHERE d.project_id = :projectId
                          AND NOT EXISTS (SELECT 1 FROM gata_split_word_decisions s
                                          WHERE s.project_id = :projectId AND s.form_key = w.form_key)
                        GROUP BY w.form_key
                        HAVING bool_or(w.decision = 'UNDECIDED')
                        ORDER BY sum(w.occurrences) DESC, w.form_key
                        LIMIT :limit
                        """)
                .param("projectId", projectId)
                .param("limit", limit)
                .query((rs, n) -> new OpenForm(rs.getString("form_key"), rs.getString("form"), rs.getString("joined"),
                        rs.getLong("occurrences"), rs.getLong("joined_count")))
                .list();
    }

    public long openCount(UUID projectId) {
        return jdbc.sql("""
                        SELECT count(DISTINCT w.form_key)
                        FROM gata_run_split_words w
                        JOIN gata_documents d ON d.active_run_id = w.ingestion_run_id
                        WHERE d.project_id = :projectId AND w.decision = 'UNDECIDED'
                          AND NOT EXISTS (SELECT 1 FROM gata_split_word_decisions s
                                          WHERE s.project_id = :projectId AND s.form_key = w.form_key)
                        """)
                .param("projectId", projectId)
                .query(Long.class)
                .single();
    }

    /**
     * Texts of the project's active chunks that contain the form, for sentences around it. An
     * UNDECIDED form is still printed with its hyphen in chunk text, so a substring match finds it;
     * the trigram index on active chunk text serves it.
     */
    public List<String> texts(UUID projectId, String formKey, int limit) {
        int dash = formKey.indexOf('-');
        String a = formKey.substring(0, dash);
        String b = formKey.substring(dash + 1);
        return jdbc.sql("""
                        SELECT text FROM gata_chunks
                        WHERE active AND project_id = :projectId
                          AND (text ILIKE :tight OR text ILIKE :spaced)
                        ORDER BY document_id, ordinal
                        LIMIT :limit
                        """)
                .param("projectId", projectId)
                .param("tight", "%" + a + "-" + b + "%")
                .param("spaced", "%" + a + "- " + b + "%")
                .param("limit", limit)
                .query(String.class)
                .list();
    }

    /** A model decision; a decision already stored (a reviewer's above all) is left alone. */
    public boolean insertModel(UUID projectId, OpenForm form, SplitWordDecision decision, String model,
                               String promptVersion) {
        return jdbc.sql("""
                        INSERT INTO gata_split_word_decisions (project_id, form_key, form, joined, decision, source,
                            model, prompt_version)
                        VALUES (:projectId, :formKey, :form, :joined, :decision, 'MODEL', :model, :promptVersion)
                        ON CONFLICT (project_id, form_key) DO NOTHING
                        """)
                .param("projectId", projectId)
                .param("formKey", form.formKey())
                .param("form", form.form())
                .param("joined", form.joined())
                .param("decision", decision.code())
                .param("model", model)
                .param("promptVersion", promptVersion)
                .update() == 1;
    }

    /** A reviewer's decision, replacing any other. */
    public DecisionRow upsertReviewer(UUID projectId, String formKey, String form, String joined,
                                      SplitWordDecision decision) {
        return jdbc.sql("""
                        INSERT INTO gata_split_word_decisions (project_id, form_key, form, joined, decision, source)
                        VALUES (:projectId, :formKey, :form, :joined, :decision, 'REVIEWER')
                        ON CONFLICT (project_id, form_key) DO UPDATE
                            SET decision = EXCLUDED.decision, source = 'REVIEWER', model = NULL,
                                prompt_version = NULL, decided_at = now()
                        RETURNING form_key, form, joined, decision, source, model, prompt_version, decided_at
                        """)
                .param("projectId", projectId)
                .param("formKey", formKey)
                .param("form", form)
                .param("joined", joined)
                .param("decision", decision.code())
                .query((rs, n) -> new DecisionRow(rs.getString("form_key"), rs.getString("form"), rs.getString("joined"),
                        SplitWordDecision.valueOf(rs.getString("decision")), Source.valueOf(rs.getString("source")),
                        null, null, rs.getObject("decided_at", OffsetDateTime.class).toInstant()))
                .single();
    }

    public boolean delete(UUID projectId, String formKey) {
        return jdbc.sql("DELETE FROM gata_split_word_decisions WHERE project_id = :projectId AND form_key = :formKey")
                .param("projectId", projectId)
                .param("formKey", formKey)
                .update() == 1;
    }

    /** How the form was printed in the project's runs, for a reviewer's decision on it. */
    public Optional<OpenForm> seen(UUID projectId, String formKey) {
        return jdbc.sql("""
                        SELECT w.form_key, min(w.form) AS form, min(w.joined) AS joined,
                               sum(w.occurrences) AS occurrences, sum(w.joined_count) AS joined_count
                        FROM gata_run_split_words w
                        JOIN gata_documents d ON d.active_run_id = w.ingestion_run_id
                        WHERE d.project_id = :projectId AND w.form_key = :formKey
                        GROUP BY w.form_key
                        """)
                .param("projectId", projectId)
                .param("formKey", formKey)
                .query((rs, n) -> new OpenForm(rs.getString("form_key"), rs.getString("form"), rs.getString("joined"),
                        rs.getLong("occurrences"), rs.getLong("joined_count")))
                .optional();
    }
}
