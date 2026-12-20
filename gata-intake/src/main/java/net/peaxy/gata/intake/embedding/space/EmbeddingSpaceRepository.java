package net.peaxy.gata.intake.embedding.space;

import net.peaxy.gata.core.embedding.Canary;
import net.peaxy.gata.core.embedding.CanaryResult;
import net.peaxy.gata.core.embedding.EmbeddingSpec;
import net.peaxy.gata.core.embedding.Vectors;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace.IndexPrecision;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace.SpaceStatus;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace.Variant;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * gata_embedding_spaces, gata_embedding_canaries, and gata_embedding_checks through JdbcClient.
 * Vectors travel in pgvector's text form ({@link Vectors}), so no driver type registration is needed.
 *
 * <p>Coded values are bound by their codes. The status literals in the SQL below ({@code 'ACTIVE'},
 * {@code 'RETIRED'}) are the same codes written out, because they are part of the statement text.
 *
 * <p>Methods run in the caller's transaction, or each in its own when there is none. The index
 * statements must run with none: {@code CREATE INDEX CONCURRENTLY} refuses to run inside a transaction.
 */
@Repository
public class EmbeddingSpaceRepository {

    private static final String SPACE_COLUMNS = """
            s.id, s.name, s.fingerprint, s.spec_version, s.spec, s.model_id, s.model_revision, s.dimension,
            s.pooling, s.normalized, s.distance, s.document_template, s.tokenizer_sha256, s.query_template,
            s.canary_instruction, s.max_input_tokens, s.special_tokens, s.index_precision, s.hnsw_m,
            s.hnsw_ef_construction, s.min_canary_cosine, s.status, s.created, s.activated_at, s.retired_at""";

    /**
     * A space with what the API shows next to it.
     *
     * @param indexValid true when both of its indexes exist and are valid, false when both exist and
     *                   one is not, null when either is missing
     */
    public record SpaceRow(EmbeddingSpace space, @Nullable Boolean indexValid, @Nullable CheckRow lastCheck) {
    }

    public record CheckRow(UUID id, short spaceId, Instant checkedAt, CheckContext context, String url,
                           String servedModel, String buildVersion, double minCosine, int worstCanaryNo, boolean passed) {
    }

    private static final RowMapper<EmbeddingSpace> SPACE = (rs, n) -> space(rs);

    private final JdbcClient jdbc;

    public EmbeddingSpaceRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- spaces

    public Optional<EmbeddingSpace> findById(short id) {
        return jdbc.sql("SELECT " + SPACE_COLUMNS + " FROM gata_embedding_spaces s WHERE s.id = :id")
                .param("id", id)
                .query(SPACE)
                .optional();
    }

    public Optional<EmbeddingSpace> findByFingerprint(String fingerprint) {
        return jdbc.sql("SELECT " + SPACE_COLUMNS + " FROM gata_embedding_spaces s WHERE s.fingerprint = :fingerprint")
                .param("fingerprint", fingerprint)
                .query(SPACE)
                .optional();
    }

    public Optional<EmbeddingSpace> findActive() {
        return jdbc.sql("SELECT " + SPACE_COLUMNS + " FROM gata_embedding_spaces s WHERE s.status = 'ACTIVE'")
                .query(SPACE)
                .optional();
    }

    /** Spaces that receive vectors: the ACTIVE one and any BUILDING ones. */
    public List<EmbeddingSpace> findReceiving() {
        return jdbc.sql("SELECT " + SPACE_COLUMNS + " FROM gata_embedding_spaces s"
                        + " WHERE s.status IN ('ACTIVE', 'BUILDING') ORDER BY s.id")
                .query(SPACE)
                .list();
    }

    /**
     * Every space with the state of its two indexes and its latest check. One query: the index
     * state comes from pg_index, the check from a lateral join.
     */
    public List<SpaceRow> findAllWithState() {
        return jdbc.sql("""
                        SELECT %s,
                               (SELECT CASE WHEN count(*) = 2 THEN bool_and(i.indisvalid) END
                                FROM pg_class c
                                JOIN pg_index i ON i.indexrelid = c.oid
                                WHERE c.relname IN ('gata_chunk_embeddings_s' || s.id || '_content_hnsw',
                                                    'gata_chunk_embeddings_s' || s.id || '_question_hnsw')
                                  AND c.relnamespace = to_regnamespace(current_schema())::oid) AS index_valid,
                               k.id AS check_id, k.checked_at, k.context, k.url, k.served_model, k.build_version,
                               k.min_cosine, k.worst_canary_no, k.passed
                        FROM gata_embedding_spaces s
                        LEFT JOIN LATERAL (
                            SELECT * FROM gata_embedding_checks k
                            WHERE k.space_id = s.id
                            ORDER BY k.checked_at DESC
                            LIMIT 1) k ON true
                        ORDER BY s.id
                        """.formatted(SPACE_COLUMNS))
                .query((rs, n) -> new SpaceRow(space(rs), (Boolean) rs.getObject("index_valid"),
                        rs.getObject("check_id") == null ? null : check(rs, "check_id", rs.getShort("id"))))
                .list();
    }

    /**
     * Serializes registration and status changes across instances for the rest of the
     * transaction. Two instances starting with a new model would otherwise both try to register it.
     */
    public void lockSpaces() {
        // Selects a constant: the lock function returns void, which maps to no Java value.
        jdbc.sql("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtext('gata_embedding_spaces'))) lock")
                .query(Integer.class)
                .single();
    }

    /**
     * Stores a new space. The database checks that spec, fingerprint, and the spec's columns agree,
     * so a Java and SQL canonical form that drifted apart fails here instead of storing a wrong identity.
     */
    public EmbeddingSpace insert(EmbeddingSpec spec, String queryTemplate, String canaryInstruction, int maxInputTokens,
                                 int specialTokens, IndexPrecision precision, double minCanaryCosine, SpaceStatus status) {
        return jdbc.sql("""
                        INSERT INTO gata_embedding_spaces AS s (name, fingerprint, spec_version, spec, model_id,
                            model_revision, dimension, pooling, normalized, distance, document_template,
                            tokenizer_sha256, query_template, canary_instruction, max_input_tokens, special_tokens,
                            index_precision, min_canary_cosine, status, activated_at)
                        VALUES (:name, :fingerprint, :specVersion, :spec, :modelId, :modelRevision, :dimension,
                            :pooling, :normalized, :distance, :documentTemplate, :tokenizerSha256, :queryTemplate,
                            :canaryInstruction, :maxInputTokens, :specialTokens, :indexPrecision, :minCanaryCosine,
                            :status, CASE WHEN :status = 'ACTIVE' THEN now() END)
                        RETURNING %s
                        """.formatted(SPACE_COLUMNS))
                .param("name", spec.name())
                .param("fingerprint", spec.fingerprint())
                .param("specVersion", (short) spec.specVersion())
                .param("spec", spec.canonical())
                .param("modelId", spec.modelId())
                .param("modelRevision", spec.modelRevision())
                .param("dimension", spec.dimension())
                .param("pooling", spec.pooling().code())
                .param("normalized", spec.normalized())
                .param("distance", spec.distance().code())
                .param("documentTemplate", spec.documentTemplate())
                .param("tokenizerSha256", spec.tokenizerSha256())
                .param("queryTemplate", queryTemplate)
                .param("canaryInstruction", canaryInstruction)
                .param("maxInputTokens", maxInputTokens)
                .param("specialTokens", (short) specialTokens)
                .param("indexPrecision", precision.code())
                .param("minCanaryCosine", minCanaryCosine)
                .param("status", status.code())
                .query(SPACE)
                .single();
    }

    /** Retires the current ACTIVE space, if another, and activates this one; the caller holds {@link #lockSpaces}. */
    public void activate(short id) {
        jdbc.sql("""
                        UPDATE gata_embedding_spaces
                        SET status = 'RETIRED', retired_at = now()
                        WHERE status = 'ACTIVE' AND id <> :id
                        """)
                .param("id", id)
                .update();
        jdbc.sql("""
                        UPDATE gata_embedding_spaces
                        SET status = 'ACTIVE', activated_at = now(), retired_at = NULL
                        WHERE id = :id
                        """)
                .param("id", id)
                .update();
    }

    public void setStatus(short id, SpaceStatus status) {
        jdbc.sql("""
                        UPDATE gata_embedding_spaces
                        SET status = :status,
                            retired_at = CASE WHEN :status = 'RETIRED' THEN now() END
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("status", status.code())
                .update();
    }

    /** Deletes a RETIRED space; its canaries, checks, and vectors go with it (ON DELETE CASCADE). */
    public boolean deleteRetired(short id) {
        return jdbc.sql("DELETE FROM gata_embedding_spaces WHERE id = :id AND status = 'RETIRED'")
                .param("id", id)
                .update() == 1;
    }

    /**
     * Vectors active chunks lack in the space: chunks without a CONTENT vector plus questions of
     * active chunks without a QUESTION vector. What activating the space would leave unsearchable.
     */
    public long countActiveMissingVectors(short spaceId) {
        return jdbc.sql("""
                        SELECT (SELECT count(*)
                                FROM gata_chunks c
                                WHERE c.active
                                  AND NOT EXISTS (
                                      SELECT 1 FROM gata_chunk_embeddings e
                                      WHERE e.space_id = :spaceId AND e.chunk_id = c.id AND e.variant = 'CONTENT'))
                             + (SELECT count(*)
                                FROM gata_chunk_questions q
                                JOIN gata_chunks c ON c.id = q.chunk_id
                                WHERE c.active
                                  AND NOT EXISTS (
                                      SELECT 1 FROM gata_chunk_embeddings e
                                      WHERE e.space_id = :spaceId AND e.chunk_id = q.chunk_id
                                        AND e.variant = 'QUESTION' AND e.variant_no = q.question_no))
                        """)
                .param("spaceId", spaceId)
                .query(Long.class)
                .single();
    }

    // ---------------------------------------------------------------- canaries

    public void insertCanaries(short spaceId, List<Canary> canaries) {
        for (Canary c : canaries) {
            jdbc.sql("""
                            INSERT INTO gata_embedding_canaries (space_id, canary_no, role, text, embedding)
                            VALUES (:spaceId, :canaryNo, :role, :text, CAST(:embedding AS vector))
                            """)
                    .param("spaceId", spaceId)
                    .param("canaryNo", (short) c.canaryNo())
                    .param("role", c.role().code())
                    .param("text", c.text())
                    .param("embedding", Vectors.literal(c.reference()))
                    .update();
        }
    }

    public List<Canary> canaries(short spaceId) {
        return jdbc.sql("""
                        SELECT canary_no, role, text, embedding::text AS embedding
                        FROM gata_embedding_canaries
                        WHERE space_id = :spaceId
                        ORDER BY canary_no
                        """)
                .param("spaceId", spaceId)
                .query((rs, n) -> new Canary(rs.getInt("canary_no"), Canary.Role.valueOf(rs.getString("role")),
                        rs.getString("text"), Vectors.parse(rs.getString("embedding"))))
                .list();
    }

    // ---------------------------------------------------------------- checks

    public CheckRow insertCheck(short spaceId, CheckContext context, String url, String servedModel,
                                String buildVersion, CanaryResult result) {
        return jdbc.sql("""
                        INSERT INTO gata_embedding_checks (space_id, context, url, served_model, build_version,
                            min_cosine, worst_canary_no, passed)
                        VALUES (:spaceId, :context, :url, :servedModel, :buildVersion, :minCosine, :worstCanaryNo, :passed)
                        RETURNING id, space_id, checked_at, context, url, served_model, build_version, min_cosine,
                            worst_canary_no, passed
                        """)
                .param("spaceId", spaceId)
                .param("context", context.code())
                .param("url", url)
                .param("servedModel", servedModel)
                .param("buildVersion", buildVersion)
                .param("minCosine", result.minCosine())
                .param("worstCanaryNo", (short) result.worstCanaryNo())
                .param("passed", result.passed())
                .query((rs, n) -> check(rs, "id", rs.getShort("space_id")))
                .single();
    }

    public Optional<CheckRow> latestCheck(short spaceId) {
        return jdbc.sql("""
                        SELECT id, space_id, checked_at, context, url, served_model, build_version, min_cosine,
                            worst_canary_no, passed
                        FROM gata_embedding_checks
                        WHERE space_id = :spaceId
                        ORDER BY checked_at DESC
                        LIMIT 1
                        """)
                .param("spaceId", spaceId)
                .query((rs, n) -> check(rs, "id", rs.getShort("space_id")))
                .optional();
    }

    // ---------------------------------------------------------------- index

    /** Whether the space's index of the variant exists and is valid; empty when it does not exist. */
    public Optional<Boolean> indexValid(EmbeddingSpace space, Variant variant) {
        return indexValid(space.indexName(variant));
    }

    /** Whether the space still has the single index it had before it had one per variant. */
    public boolean legacyIndexExists(EmbeddingSpace space) {
        return indexValid(space.legacyIndexName()).isPresent();
    }

    private Optional<Boolean> indexValid(String name) {
        return jdbc.sql("""
                        SELECT i.indisvalid
                        FROM pg_class c
                        JOIN pg_index i ON i.indexrelid = c.oid
                        WHERE c.relname = :name
                          AND c.relnamespace = to_regnamespace(current_schema())::oid
                        """)
                .param("name", name)
                .query(Boolean.class)
                .optional();
    }

    /** Runs a statement built by {@link EmbeddingSpace} (index DDL). Must be called outside a transaction. */
    public void execute(String sql) {
        jdbc.sql(sql).update();
    }

    // ---------------------------------------------------------------- mapping

    private static EmbeddingSpace space(ResultSet rs) throws SQLException {
        EmbeddingSpec spec = new EmbeddingSpec(rs.getShort("spec_version"), rs.getString("model_id"),
                rs.getString("model_revision"), rs.getInt("dimension"), EmbeddingSpec.Pooling.valueOf(rs.getString("pooling")),
                rs.getBoolean("normalized"), EmbeddingSpec.Distance.valueOf(rs.getString("distance")),
                rs.getString("document_template"), rs.getString("tokenizer_sha256"));
        // The database guarantees the stored spec matches its columns. This guarantees Java reads
        // them back to the same spec: a canonical form changed in Java alone would fail here.
        if (!spec.fingerprint().equals(rs.getString("fingerprint"))) {
            throw new IllegalStateException("Embedding space " + rs.getShort("id") + " reads back with fingerprint "
                    + spec.fingerprint() + " but stores " + rs.getString("fingerprint")
                    + "; EmbeddingSpec.canonical() no longer matches gata_embedding_spec_canonical()");
        }
        return new EmbeddingSpace(rs.getShort("id"), rs.getString("name"), spec, rs.getString("query_template"),
                rs.getString("canary_instruction"), rs.getInt("max_input_tokens"), rs.getShort("special_tokens"),
                IndexPrecision.ofSql(rs.getString("index_precision")), rs.getShort("hnsw_m"),
                rs.getShort("hnsw_ef_construction"), rs.getDouble("min_canary_cosine"),
                SpaceStatus.valueOf(rs.getString("status")), instant(rs, "created"), instant(rs, "activated_at"),
                instant(rs, "retired_at"));
    }

    private static CheckRow check(ResultSet rs, String idColumn, short spaceId) throws SQLException {
        return new CheckRow(rs.getObject(idColumn, UUID.class), spaceId, instant(rs, "checked_at"),
                CheckContext.valueOf(rs.getString("context")), rs.getString("url"), rs.getString("served_model"),
                rs.getString("build_version"), rs.getDouble("min_cosine"), rs.getShort("worst_canary_no"),
                rs.getBoolean("passed"));
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
