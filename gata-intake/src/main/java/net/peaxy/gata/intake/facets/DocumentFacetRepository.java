package net.peaxy.gata.intake.facets;

import net.peaxy.gata.core.facet.FacetKind;
import net.peaxy.gata.core.facet.FacetStatus;
import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.intake.chunking.GenerationStatus;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.llm.failure.ItemRef;
import net.peaxy.gata.intake.llm.failure.LlmFailureRepository;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Array;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * gata_document_facets and gata_document_facet_sets, and what step 650 reads about a document.
 *
 * <p>Facets belong to the document, not to a run: a reviewer's correction outlives a re-ingestion. The
 * status literals in the SQL are codes of {@link FacetStatus} written out, because they are part of the
 * statement text rather than parameters.
 */
@Repository
public class DocumentFacetRepository {

    /** The last time the model was asked about the document. */
    public record StoredSet(GenerationStatus status, String inputSha256, String model, String promptVersion,
                            Instant created) {
    }

    /** A facet as stored. {@code evidence} is null for a reviewer's own value. */
    public record FacetRow(UUID id, UUID documentId, FacetKind facet, String value, List<String> aliases,
                           FacetStatus status, FacetSource source, @Nullable String evidence, Instant created,
                           Instant updated) {

        public FacetRow {
            aliases = List.copyOf(aliases);
        }
    }

    /**
     * A document and how its last asking went; the fields after {@code document} are null when the
     * model was never asked.
     *
     * @param refused facets the evidence check left out: facet, value, evidence, reason
     */
    public record DocumentRow(UUID documentId, String document, @Nullable GenerationStatus setStatus,
                              @Nullable String error, @Nullable String model, @Nullable Instant asked,
                              @Nullable JsonNode refused) {
    }

    /** How the document's facets stand. */
    public record Totals(int proposed, int confirmed, int rejected) {
    }

    private static final String COLUMNS =
            "f.id, f.document_id, f.facet, f.value, f.aliases, f.status, f.source, f.evidence, f.created, f.updated";

    private static final RowMapper<FacetRow> FACET = (rs, n) -> new FacetRow(rs.getObject("id", UUID.class),
            rs.getObject("document_id", UUID.class), FacetKind.valueOf(rs.getString("facet")), rs.getString("value"),
            strings(rs.getArray("aliases")), FacetStatus.valueOf(rs.getString("status")),
            FacetSource.valueOf(rs.getString("source")), rs.getString("evidence"),
            rs.getObject("created", OffsetDateTime.class).toInstant(),
            rs.getObject("updated", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final LlmFailureRepository failures;

    public DocumentFacetRepository(JdbcClient jdbc, JsonMapper json, LlmFailureRepository failures) {
        this.jdbc = jdbc;
        this.json = json;
        this.failures = failures;
    }

    // ---------------------------------------------------------------- what the step reads

    /**
     * The document as step 400 stored it for the run. Passages are printed text (TEXT and TABLE_ROWS);
     * descriptions of figures and tables are another model's words and are left out.
     */
    public FacetInput.Document document(UUID runId) {
        List<FacetInput.Passage> passages = jdbc.sql("""
                        SELECT first_page_idx, text FROM gata_chunks
                        WHERE ingestion_run_id = :runId AND kind = ANY (CAST(:kinds AS text[]))
                        ORDER BY ordinal
                        """)
                .param("runId", runId)
                .param("kinds", array(List.of(ChunkKind.TEXT.code(), ChunkKind.TABLE_ROWS.code())))
                .query((rs, n) -> new FacetInput.Passage(rs.getInt("first_page_idx"), rs.getString("text")))
                .list();
        List<String> headings = jdbc.sql("""
                        SELECT heading FROM gata_sections
                        WHERE ingestion_run_id = :runId AND parent_no = 0 AND kind <> 'NAVIGATION'
                        ORDER BY section_no
                        """)
                .param("runId", runId)
                .query(String.class)
                .list();
        return jdbc.sql("""
                        SELECT d.original_filename, r.printed_document_id, c.name AS customer, p.name AS project,
                               (SELECT split_part(k.header, E'\\n', 1) FROM gata_chunks k
                                WHERE k.ingestion_run_id = r.id ORDER BY k.ordinal LIMIT 1) AS document_line
                        FROM gata_ingestion_runs r
                        JOIN gata_document_versions v ON v.id = r.version_id
                        JOIN gata_documents d ON d.id = v.document_id
                        JOIN gata_projects p ON p.id = d.project_id
                        JOIN gata_customers c ON c.id = p.customer_id
                        WHERE r.id = :runId
                        """)
                .param("runId", runId)
                .query((rs, n) -> new FacetInput.Document(rs.getString("original_filename"), rs.getString("document_line"),
                        rs.getString("printed_document_id"), List.of(rs.getString("customer"), rs.getString("project")),
                        headings, passages))
                .single();
    }

    public Optional<StoredSet> set(UUID documentId) {
        return jdbc.sql("""
                        SELECT status, input_sha256, model, prompt_version, created
                        FROM gata_document_facet_sets WHERE document_id = :documentId
                        """)
                .param("documentId", documentId)
                .query((rs, n) -> new StoredSet(GenerationStatus.valueOf(rs.getString("status")),
                        rs.getString("input_sha256"), rs.getString("model"), rs.getString("prompt_version"),
                        rs.getObject("created", OffsetDateTime.class).toInstant()))
                .optional();
    }

    // ---------------------------------------------------------------- what the step writes

    /**
     * Stores the model's answer: its facets replace the document's PROPOSED ones, and what a person
     * confirmed or rejected stays, also against a proposal with the same key.
     */
    @Transactional
    public void store(UUID runId, UUID documentId, String inputSha256, String model, String promptVersion,
                      FacetProposer.Result result) {
        jdbc.sql("DELETE FROM gata_document_facets WHERE document_id = :documentId AND status = 'PROPOSED'")
                .param("documentId", documentId)
                .update();
        int stored = 0;
        for (FacetEvidence.Accepted a : result.checked().accepted()) {
            stored += jdbc.sql("""
                            INSERT INTO gata_document_facets (document_id, facet, value, value_key, aliases, status,
                                source, evidence)
                            VALUES (:documentId, :facet, :value, :key, CAST(:aliases AS text[]), 'PROPOSED', 'MODEL',
                                :evidence)
                            ON CONFLICT (document_id, facet, value_key) DO NOTHING
                            """)
                    .param("documentId", documentId)
                    .param("facet", a.facet().code())
                    .param("value", a.value())
                    .param("key", a.key())
                    .param("aliases", array(a.aliases()))
                    .param("evidence", a.evidence())
                    .update();
        }
        writeSet(documentId, GenerationStatus.DONE, inputSha256, model, promptVersion, stored,
                json.writeValueAsString(result.checked().refused()), result.durationMs(), null);
        failures.clear(runId, Step.DOCUMENT_FACETS, ItemRef.DOCUMENT_KEY);
    }

    /** Records that no answer could be used. Facets of an earlier answer stay: they are still the best known. */
    @Transactional
    public void storeFailure(UUID runId, UUID documentId, String inputSha256, String model, String promptVersion,
                             FacetProposer.Failure failure, ItemRef item) {
        writeSet(documentId, GenerationStatus.FAILED, inputSha256, model, promptVersion, 0, "[]", failure.durationMs(),
                failure.error());
        failures.replace(runId, Step.DOCUMENT_FACETS, item, promptVersion, failure.calls());
    }

    private void writeSet(UUID documentId, GenerationStatus status, String inputSha256, String model,
                          String promptVersion, int proposed, String refused, long durationMs, @Nullable String error) {
        jdbc.sql("""
                        INSERT INTO gata_document_facet_sets (document_id, status, input_sha256, model, prompt_version,
                            proposed, refused, duration_ms, error)
                        VALUES (:documentId, :status, :sha, :model, :promptVersion, :proposed, CAST(:refused AS jsonb),
                            :durationMs, :error)
                        ON CONFLICT (document_id) DO UPDATE
                            SET status = EXCLUDED.status, input_sha256 = EXCLUDED.input_sha256, model = EXCLUDED.model,
                                prompt_version = EXCLUDED.prompt_version, proposed = EXCLUDED.proposed,
                                refused = EXCLUDED.refused, duration_ms = EXCLUDED.duration_ms, error = EXCLUDED.error,
                                created = now()
                        """)
                .param("documentId", documentId)
                .param("status", status.code())
                .param("sha", inputSha256)
                .param("model", model)
                .param("promptVersion", promptVersion)
                .param("proposed", proposed)
                .param("refused", refused)
                .param("durationMs", durationMs)
                .param("error", error)
                .update();
    }

    public Totals totals(UUID documentId) {
        return jdbc.sql("""
                        SELECT count(*) FILTER (WHERE status = 'PROPOSED')  AS proposed,
                               count(*) FILTER (WHERE status = 'CONFIRMED') AS confirmed,
                               count(*) FILTER (WHERE status = 'REJECTED')  AS rejected
                        FROM gata_document_facets WHERE document_id = :documentId
                        """)
                .param("documentId", documentId)
                .query((rs, n) -> new Totals(rs.getInt("proposed"), rs.getInt("confirmed"), rs.getInt("rejected")))
                .single();
    }

    // ---------------------------------------------------------------- the review API

    /** The project's active documents by file name, or with a document id that one alone, in any state. */
    public List<DocumentRow> documents(@Nullable UUID projectId, @Nullable UUID documentId) {
        return jdbc.sql("""
                        SELECT d.id, d.original_filename, s.status, s.error, s.model, s.created,
                               s.refused::text AS refused
                        FROM gata_documents d
                        LEFT JOIN gata_document_facet_sets s ON s.document_id = d.id
                        WHERE (d.project_id = CAST(:projectId AS uuid) AND d.status = 'ACTIVE')
                           OR d.id = CAST(:documentId AS uuid)
                        ORDER BY lower(d.original_filename), d.id
                        """)
                .param("projectId", projectId)
                .param("documentId", documentId)
                .query((rs, n) -> {
                    String status = rs.getString("status");
                    String refused = rs.getString("refused");
                    return new DocumentRow(rs.getObject("id", UUID.class), rs.getString("original_filename"),
                            status == null ? null : GenerationStatus.valueOf(status), rs.getString("error"),
                            rs.getString("model"), status == null ? null
                            : rs.getObject("created", OffsetDateTime.class).toInstant(),
                            refused == null ? null : json.readTree(refused));
                })
                .list();
    }

    /** Facets of the documents, in the order {@link FacetKind} declares and then by value. */
    public List<FacetRow> facets(Collection<UUID> documentIds, @Nullable FacetStatus status, @Nullable FacetKind facet) {
        if (documentIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + COLUMNS + """

                        FROM gata_document_facets f
                        WHERE f.document_id = ANY (CAST(:ids AS uuid[]))
                          AND (CAST(:status AS text) IS NULL OR f.status = :status)
                          AND (CAST(:facet AS text) IS NULL OR f.facet = :facet)
                        ORDER BY f.document_id, array_position(CAST(:kinds AS text[]), f.facet::text), f.value_key
                        """)
                .param("ids", array(documentIds.stream().map(UUID::toString).toList()))
                .param("status", status == null ? null : status.code())
                .param("facet", facet == null ? null : facet.code())
                .param("kinds", array(Arrays.stream(FacetKind.values()).map(FacetKind::code).toList()))
                .query(FACET)
                .list();
    }

    public Optional<FacetRow> find(UUID documentId, UUID facetId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gata_document_facets f WHERE f.document_id = :documentId AND f.id = :id")
                .param("documentId", documentId)
                .param("id", facetId)
                .query(FACET)
                .optional();
    }

    /** The document's makes in use, which a model's value is stored without. */
    public List<String> makes(UUID documentId) {
        return jdbc.sql("""
                        SELECT value FROM gata_document_facets
                        WHERE document_id = :documentId AND facet = 'MAKE' AND status <> 'REJECTED'
                        """)
                .param("documentId", documentId)
                .query(String.class)
                .list();
    }

    /** A reviewer's facet, CONFIRMED; it takes the place of a proposed or rejected one with the same key. */
    public FacetRow add(UUID documentId, FacetKind facet, String value, String key, List<String> aliases) {
        return jdbc.sql("""
                        INSERT INTO gata_document_facets AS f (document_id, facet, value, value_key, aliases, status, source)
                        VALUES (:documentId, :facet, :value, :key, CAST(:aliases AS text[]), 'CONFIRMED', 'REVIEWER')
                        ON CONFLICT (document_id, facet, value_key) DO UPDATE
                            SET value = EXCLUDED.value, aliases = EXCLUDED.aliases, status = 'CONFIRMED',
                                source = 'REVIEWER', evidence = NULL
                        RETURNING %s
                        """.formatted(COLUMNS))
                .param("documentId", documentId)
                .param("facet", facet.code())
                .param("value", value)
                .param("key", key)
                .param("aliases", array(aliases))
                .query(FACET)
                .single();
    }

    /**
     * Writes a reviewed facet; empty when a rerun of the step replaced it meanwhile.
     *
     * @throws org.springframework.dao.DuplicateKeyException when the document has the new value already
     */
    public Optional<FacetRow> update(FacetRow facet, String key) {
        return jdbc.sql("""
                        UPDATE gata_document_facets AS f
                        SET value = :value, value_key = :key, aliases = CAST(:aliases AS text[]), status = :status,
                            source = :source, evidence = :evidence
                        WHERE f.document_id = :documentId AND f.id = :id
                        RETURNING %s
                        """.formatted(COLUMNS))
                .param("value", facet.value())
                .param("key", key)
                .param("aliases", array(facet.aliases()))
                .param("status", facet.status().code())
                .param("source", facet.source().code())
                .param("evidence", facet.evidence())
                .param("documentId", facet.documentId())
                .param("id", facet.id())
                .query(FACET)
                .optional();
    }

    public boolean projectActive(UUID projectId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM gata_projects WHERE id = :id AND deleted_at IS NULL)")
                .param("id", projectId).query(Boolean.class).single();
    }

    private static List<String> strings(Array array) throws SQLException {
        return Arrays.asList((String[]) array.getArray());
    }

    /** A Postgres array literal; every element quoted, with backslash and quote escaped. */
    private static String array(Collection<String> values) {
        return values.stream().map(v -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(",", "{", "}"));
    }
}
