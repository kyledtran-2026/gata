package net.peaxy.gata.intake.embedding.chunk;

import net.peaxy.gata.intake.embedding.Vectors;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace.Variant;
import net.peaxy.gata.intake.embedding.token.TokenCounter;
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
 * <p>A chunk has one CONTENT vector (variant_no 0) and one QUESTION vector per stored question
 * (variant_no = question_no). Both are embedded through the space's document template: the query
 * instruction belongs to the project and changes without re-embedding anything, so stored vectors
 * never depend on it.
 *
 * <p>Inserts leave out project_id and active: the table's trigger copies them from the chunk, so
 * they cannot disagree with it. Inserts ignore a vector that already exists ({@code ON CONFLICT DO
 * NOTHING}), so a retried attempt or a backfill running next to step 70 never fails on one.
 */
@Repository
public class ChunkEmbeddingRepository {

    /**
     * A vector a chunk lacks in a space.
     *
     * @param variantNo        0 for CONTENT; the question's number for QUESTION
     * @param ordinal          the chunk's position in its document, for progress names
     * @param embedText        what is embedded: header and text (gata_chunk_embed_text), or the question
     * @param tokenCount       tokens of embedText by the tokenizer in tokenizerSha256
     * @param tokenizerSha256  tokenizer that counted tokenCount; empty for a question, which is counted
     *                         by {@link #counted} before it is embedded
     */
    public record PendingVector(UUID chunkId, Variant variant, int variantNo, int ordinal, String embedText,
                                int tokenCount, String tokenizerSha256) {

        /**
         * This vector with its tokens counted by the space's tokenizer. A chunk counted by the same
         * tokenizer keeps its stored count; a question, or a chunk counted by another tokenizer, is
         * counted now, because its stored count does not apply.
         */
        public PendingVector counted(TokenCounter tokens, String spaceTokenizer) {
            return tokenizerSha256.equals(spaceTokenizer) ? this
                    : new PendingVector(chunkId, variant, variantNo, ordinal, embedText, tokens.count(embedText),
                    spaceTokenizer);
        }

        /** "chunk 12" or "question 3 of chunk 12", for messages. */
        public String label() {
            return variant == Variant.CONTENT ? "Chunk " + ordinal : "Question " + variantNo + " of chunk " + ordinal;
        }
    }

    /** One vector to store. */
    public record NewVector(UUID chunkId, Variant variant, int variantNo, float[] embedding) {
    }

    /** A run's chunks and questions, and how many of each have a vector in a space. */
    public record Counts(int chunks, int contentVectors, int questions, int questionVectors) {

        public int vectors() {
            return contentVectors + questionVectors;
        }

        /** Every chunk and every question has its vector. */
        public boolean complete() {
            return contentVectors >= chunks && questionVectors >= questions;
        }
    }

    /**
     * What step 70 did for a run in a space. Vector counts cover content and questions together.
     *
     * @param vectors         vectors the run has in the space after the attempt: embedded + reused + kept
     * @param embedded        made by calling the model in this attempt
     * @param reused          copied from earlier vectors of the same text in this attempt
     * @param kept            already stored when the attempt started (an earlier attempt, or a rerun of the step)
     * @param questions       questions of the run's chunks
     * @param questionVectors QUESTION vectors among {@code vectors}
     */
    public record RunRecord(UUID runId, short spaceId, UUID checkId, String buildVersion, Instant startedAt,
                            Instant finishedAt, int chunks, int vectors, int embedded, int reused, int kept,
                            long inputTokens, int questions, int questionVectors) {
    }

    /**
     * What each chunk of a scope lacks: its CONTENT vector, then a QUESTION vector per question
     * without one. {@code %s} is the scope ("c.ingestion_run_id = :runId" or "c.active").
     */
    private static final String PENDING = """
            SELECT c.id AS chunk_id, 'CONTENT' AS variant, 0 AS variant_no, c.ordinal,
                   gata_chunk_embed_text(c.header, c.text) AS embed_text, c.token_count, c.tokenizer_sha256
            FROM gata_chunks c
            WHERE %1$s
              AND NOT EXISTS (
                  SELECT 1 FROM gata_chunk_embeddings x
                  WHERE x.space_id = :spaceId AND x.chunk_id = c.id AND x.variant = 'CONTENT')
            UNION ALL
            SELECT q.chunk_id, 'QUESTION', q.question_no, c.ordinal, q.question, 0, ''
            FROM gata_chunk_questions q
            JOIN gata_chunks c ON c.id = q.chunk_id
            WHERE %1$s
              AND NOT EXISTS (
                  SELECT 1 FROM gata_chunk_embeddings x
                  WHERE x.space_id = :spaceId AND x.chunk_id = q.chunk_id
                    AND x.variant = 'QUESTION' AND x.variant_no = q.question_no)
            """;

    private static final RowMapper<PendingVector> PENDING_ROW = (rs, n) -> new PendingVector(
            rs.getObject("chunk_id", UUID.class), Variant.valueOf(rs.getString("variant")), rs.getInt("variant_no"),
            rs.getInt("ordinal"), rs.getString("embed_text"), rs.getInt("token_count"), rs.getString("tokenizer_sha256"));

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ChunkEmbeddingRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Copies vectors the run lacks in the space from earlier vectors of the same text:
     * <ul>
     * <li>CONTENT: an earlier chunk of the same document with the same embed_sha256 (index
     *     gata_chunks_reuse_ix);</li>
     * <li>QUESTION: any earlier question with the same question_sha256 (index
     *     gata_chunk_questions_sha_ix). A vector depends only on its text and the space, so a
     *     question shared by two documents or two chunks is embedded once.</li>
     * </ul>
     * The newest vector wins when there are several.
     *
     * @return vectors copied
     */
    public int copyReusable(UUID runId, short spaceId) {
        int content = jdbc.sql("""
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
        int questions = jdbc.sql("""
                        INSERT INTO gata_chunk_embeddings (space_id, chunk_id, variant, variant_no, embedding)
                        SELECT DISTINCT ON (q.chunk_id, q.question_no) :spaceId, q.chunk_id, 'QUESTION', q.question_no,
                               e.embedding
                        FROM gata_chunk_questions q
                        JOIN gata_chunks c ON c.id = q.chunk_id
                        JOIN gata_chunk_questions earlier
                          ON earlier.question_sha256 = q.question_sha256
                         AND (earlier.chunk_id, earlier.question_no) <> (q.chunk_id, q.question_no)
                        JOIN gata_chunk_embeddings e
                          ON e.chunk_id = earlier.chunk_id AND e.space_id = :spaceId
                         AND e.variant = 'QUESTION' AND e.variant_no = earlier.question_no
                        WHERE c.ingestion_run_id = :runId
                          AND NOT EXISTS (
                              SELECT 1 FROM gata_chunk_embeddings x
                              WHERE x.space_id = :spaceId AND x.chunk_id = q.chunk_id
                                AND x.variant = 'QUESTION' AND x.variant_no = q.question_no)
                        ORDER BY q.chunk_id, q.question_no, e.created DESC
                        ON CONFLICT (space_id, chunk_id, variant, variant_no) DO NOTHING
                        """)
                .param("runId", runId)
                .param("spaceId", spaceId)
                .update();
        return content + questions;
    }

    /** The run's vectors missing in the space, in document order, each chunk's content before its questions. */
    public List<PendingVector> pending(UUID runId, short spaceId) {
        return jdbc.sql(PENDING.formatted("c.ingestion_run_id = :runId") + "ORDER BY ordinal, variant_no\n")
                .param("runId", runId)
                .param("spaceId", spaceId)
                .query(PENDING_ROW)
                .list();
    }

    /**
     * Up to {@code limit} vectors active chunks lack in the space (any run): what a backfill
     * embeds, page by page, until none is left.
     */
    public List<PendingVector> pendingActive(short spaceId, int limit) {
        return jdbc.sql(PENDING.formatted("c.active") + "ORDER BY chunk_id, variant_no\nLIMIT :limit\n")
                .param("spaceId", spaceId)
                .param("limit", limit)
                .query(PENDING_ROW)
                .list();
    }

    /** Stores a batch of vectors of either variant in one statement. */
    public int insert(short spaceId, List<NewVector> vectors) {
        if (vectors.isEmpty()) {
            return 0;
        }
        List<Map<String, Object>> rows = vectors.stream().map(v -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("chunk_id", v.chunkId());
            m.put("variant", v.variant().name());
            m.put("variant_no", v.variantNo());
            m.put("embedding", Vectors.literal(v.embedding()));
            return m;
        }).toList();
        return jdbc.sql("""
                        INSERT INTO gata_chunk_embeddings (space_id, chunk_id, variant, variant_no, embedding)
                        SELECT :spaceId, r.chunk_id, r.variant, r.variant_no, CAST(r.embedding AS vector)
                        FROM jsonb_to_recordset(CAST(:rows AS jsonb))
                             AS r(chunk_id uuid, variant varchar, variant_no smallint, embedding text)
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

    /** The run's chunks and questions, and how many of each have their vector in the space. */
    public Counts counts(UUID runId, short spaceId) {
        return jdbc.sql("""
                        SELECT (SELECT count(*) FROM gata_chunks c WHERE c.ingestion_run_id = :runId) AS chunks,
                               (SELECT count(*) FROM gata_chunk_embeddings e JOIN gata_chunks c ON c.id = e.chunk_id
                                WHERE c.ingestion_run_id = :runId AND e.space_id = :spaceId
                                  AND e.variant = 'CONTENT') AS content_vectors,
                               (SELECT count(*) FROM gata_chunk_questions q JOIN gata_chunks c ON c.id = q.chunk_id
                                WHERE c.ingestion_run_id = :runId) AS questions,
                               (SELECT count(*) FROM gata_chunk_embeddings e JOIN gata_chunks c ON c.id = e.chunk_id
                                WHERE c.ingestion_run_id = :runId AND e.space_id = :spaceId
                                  AND e.variant = 'QUESTION') AS question_vectors
                        """)
                .param("runId", runId)
                .param("spaceId", spaceId)
                .query((rs, n) -> new Counts(rs.getInt("chunks"), rs.getInt("content_vectors"), rs.getInt("questions"),
                        rs.getInt("question_vectors")))
                .single();
    }

    /** Writes or replaces the run's record for the space. */
    public void record(RunRecord r) {
        jdbc.sql("""
                        INSERT INTO gata_run_embeddings (ingestion_run_id, space_id, check_id, build_version, started_at,
                            finished_at, chunks, vectors, embedded, reused, kept, input_tokens, questions, question_vectors)
                        VALUES (:runId, :spaceId, :checkId, :buildVersion, :startedAt, :finishedAt, :chunks, :vectors,
                            :embedded, :reused, :kept, :inputTokens, :questions, :questionVectors)
                        ON CONFLICT (ingestion_run_id, space_id) DO UPDATE SET
                            check_id = EXCLUDED.check_id, build_version = EXCLUDED.build_version,
                            started_at = EXCLUDED.started_at, finished_at = EXCLUDED.finished_at,
                            chunks = EXCLUDED.chunks, vectors = EXCLUDED.vectors, embedded = EXCLUDED.embedded,
                            reused = EXCLUDED.reused, kept = EXCLUDED.kept, input_tokens = EXCLUDED.input_tokens,
                            questions = EXCLUDED.questions, question_vectors = EXCLUDED.question_vectors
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
                .param("questions", r.questions())
                .param("questionVectors", r.questionVectors())
                .update();
    }
}
