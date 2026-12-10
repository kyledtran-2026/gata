package local.kdt.gata.embedding.chunk;

import local.kdt.gata.embedding.Vectors;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * gata_chunk_embeddings and gata_run_embeddings through JdbcClient. Vectors travel in pgvector's
 * text form ({@link Vectors}) and are cast in SQL, so no driver type registration is needed.
 *
 * <p>Inserts leave out project_id and active: the table's trigger copies them from the chunk, so
 * they cannot disagree with it. Inserts ignore a vector that already exists ({@code ON CONFLICT DO
 * NOTHING}), so a retried attempt or a backfill running next to step 70 never fails on one.
 */
@Repository
public class ChunkEmbeddingRepository {

    /**
     * A chunk without a CONTENT vector in a space.
     *
     * @param embedText        header and text as embedded (gata_chunk_embed_text)
     * @param tokenizerSha256  tokenizer that counted tokenCount
     */
    public record PendingChunk(UUID chunkId, int ordinal, String embedText, int tokenCount, String tokenizerSha256) {
    }

    /** One vector to store. */
    public record NewVector(UUID chunkId, float[] embedding) {
    }

    /**
     * What step 70 did for a run in a space.
     *
     * @param vectors  vectors the run has in the space after the attempt: embedded + reused + kept
     * @param embedded made by calling the model in this attempt
     * @param reused   copied from earlier chunks of the document in this attempt
     * @param kept     already stored when the attempt started (an earlier attempt, or a rerun of the step)
     */
    public record RunRecord(UUID runId, short spaceId, UUID checkId, String buildVersion, Instant startedAt,
                            Instant finishedAt, int chunks, int vectors, int embedded, int reused, int kept,
                            long inputTokens) {
    }

    private static final String PENDING_COLUMNS = """
            c.id, c.ordinal, gata_chunk_embed_text(c.header, c.text) AS embed_text, c.token_count, c.tokenizer_sha256""";

    private static final RowMapper<PendingChunk> PENDING = (rs, n) -> new PendingChunk(rs.getObject("id", UUID.class),
            rs.getInt("ordinal"), rs.getString("embed_text"), rs.getInt("token_count"), rs.getString("tokenizer_sha256"));

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ChunkEmbeddingRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Copies, for every chunk of the run without a vector in the space, the vector of an earlier
     * chunk of the same document with the same embedded text (embed_sha256), the newest when there
     * are several. The lookup uses gata_chunks_reuse_ix (document_id, embed_sha256).
     *
     * @return vectors copied
     */
    public int copyReusable(UUID runId, short spaceId) {
        return jdbc.sql("""
                        INSERT INTO gata_chunk_embeddings (space_id, chunk_id, variant, variant_no, embedding)
                        SELECT DISTINCT ON (c.id) :spaceId, c.id, 'CONTENT', 0, e.embedding
                        FROM gata_chunks c
                        JOIN gata_chunks earlier
                          ON earlier.document_id = c.document_id
                         AND earlier.embed_sha256 = c.embed_sha256
                         AND earlier.id <> c.id
                        JOIN gata_chunk_embeddings e
                          ON e.chunk_id = earlier.id AND e.space_id = :spaceId AND e.variant = 'CONTENT'
                        WHERE c.ingestion_run_id = :runId
                          AND NOT EXISTS (
                              SELECT 1 FROM gata_chunk_embeddings x
                              WHERE x.space_id = :spaceId AND x.chunk_id = c.id AND x.variant = 'CONTENT')
                        ORDER BY c.id, e.created DESC
                        ON CONFLICT (space_id, chunk_id, variant, variant_no) DO NOTHING
                        """)
                .param("runId", runId)
                .param("spaceId", spaceId)
                .update();
    }

    /** The run's chunks without a CONTENT vector in the space, in document order. */
    public List<PendingChunk> pending(UUID runId, short spaceId) {
        return jdbc.sql("SELECT " + PENDING_COLUMNS + """

                        FROM gata_chunks c
                        WHERE c.ingestion_run_id = :runId
                          AND NOT EXISTS (
                              SELECT 1 FROM gata_chunk_embeddings x
                              WHERE x.space_id = :spaceId AND x.chunk_id = c.id AND x.variant = 'CONTENT')
                        ORDER BY c.ordinal
                        """)
                .param("runId", runId)
                .param("spaceId", spaceId)
                .query(PENDING)
                .list();
    }

    /**
     * Up to {@code limit} active chunks (any run) without a CONTENT vector in the space: what a
     * backfill embeds, page by page, until none is left.
     */
    public List<PendingChunk> pendingActive(short spaceId, int limit) {
        return jdbc.sql("SELECT " + PENDING_COLUMNS + """

                        FROM gata_chunks c
                        WHERE c.active
                          AND NOT EXISTS (
                              SELECT 1 FROM gata_chunk_embeddings x
                              WHERE x.space_id = :spaceId AND x.chunk_id = c.id AND x.variant = 'CONTENT')
                        ORDER BY c.id
                        LIMIT :limit
                        """)
                .param("spaceId", spaceId)
                .param("limit", limit)
                .query(PENDING)
                .list();
    }

    /** Stores a batch of CONTENT vectors in one statement. */
    public int insert(short spaceId, List<NewVector> vectors) {
        if (vectors.isEmpty()) {
            return 0;
        }
        List<Map<String, Object>> rows = vectors.stream().map(v -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("chunk_id", v.chunkId());
            m.put("embedding", Vectors.literal(v.embedding()));
            return m;
        }).toList();
        return jdbc.sql("""
                        INSERT INTO gata_chunk_embeddings (space_id, chunk_id, variant, variant_no, embedding)
                        SELECT :spaceId, r.chunk_id, 'CONTENT', 0, CAST(r.embedding AS vector)
                        FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS r(chunk_id uuid, embedding text)
                        ON CONFLICT (space_id, chunk_id, variant, variant_no) DO NOTHING
                        """)
                .param("spaceId", spaceId)
                .param("rows", json.writeValueAsString(rows))
                .update();
    }

    /**
     * Deletes the run's vectors in the space stored before {@code before}: a refresh ALL. Vectors
     * stored by an earlier attempt of the same refresh are newer and stay, so a retry continues.
     */
    public int deleteBefore(UUID runId, short spaceId, Instant before) {
        return jdbc.sql("""
                        DELETE FROM gata_chunk_embeddings e
                        USING gata_chunks c
                        WHERE e.chunk_id = c.id
                          AND c.ingestion_run_id = :runId
                          AND e.space_id = :spaceId
                          AND e.created < :before
                        """)
                .param("runId", runId)
                .param("spaceId", spaceId)
                .param("before", Timestamp.from(before))
                .update();
    }

    /** Chunks of the run, and how many of them have a CONTENT vector in the space. */
    public int[] counts(UUID runId, short spaceId) {
        return jdbc.sql("""
                        SELECT count(*) AS chunks, count(e.chunk_id) AS vectors
                        FROM gata_chunks c
                        LEFT JOIN gata_chunk_embeddings e
                          ON e.chunk_id = c.id AND e.space_id = :spaceId AND e.variant = 'CONTENT'
                        WHERE c.ingestion_run_id = :runId
                        """)
                .param("runId", runId)
                .param("spaceId", spaceId)
                .query((rs, n) -> new int[]{rs.getInt("chunks"), rs.getInt("vectors")})
                .single();
    }

    /** Writes or replaces the run's record for the space. */
    public void record(RunRecord r) {
        jdbc.sql("""
                        INSERT INTO gata_run_embeddings (ingestion_run_id, space_id, check_id, build_version, started_at,
                            finished_at, chunks, vectors, embedded, reused, kept, input_tokens)
                        VALUES (:runId, :spaceId, :checkId, :buildVersion, :startedAt, :finishedAt, :chunks, :vectors,
                            :embedded, :reused, :kept, :inputTokens)
                        ON CONFLICT (ingestion_run_id, space_id) DO UPDATE SET
                            check_id = EXCLUDED.check_id, build_version = EXCLUDED.build_version,
                            started_at = EXCLUDED.started_at, finished_at = EXCLUDED.finished_at,
                            chunks = EXCLUDED.chunks, vectors = EXCLUDED.vectors, embedded = EXCLUDED.embedded,
                            reused = EXCLUDED.reused, kept = EXCLUDED.kept, input_tokens = EXCLUDED.input_tokens
                        """)
                .param("runId", r.runId())
                .param("spaceId", r.spaceId())
                .param("checkId", r.checkId())
                .param("buildVersion", r.buildVersion())
                .param("startedAt", Timestamp.from(r.startedAt()))
                .param("finishedAt", Timestamp.from(r.finishedAt()))
                .param("chunks", r.chunks())
                .param("vectors", r.vectors())
                .param("embedded", r.embedded())
                .param("reused", r.reused())
                .param("kept", r.kept())
                .param("inputTokens", r.inputTokens())
                .update();
    }
}
