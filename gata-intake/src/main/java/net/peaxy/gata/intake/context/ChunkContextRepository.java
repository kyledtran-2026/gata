package net.peaxy.gata.intake.context;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.chunking.GenerationStatus;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import net.peaxy.gata.intake.llm.failure.ItemRef;
import net.peaxy.gata.intake.llm.failure.LlmFailureRepository;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.ToIntFunction;

/**
 * SQL for step 500: gata_chunk_contexts and the chunk header that carries the line.
 *
 * <p>A header change changes what is embedded, so the chunk's CONTENT vectors are deleted with it
 * and step 700 embeds the chunk again; its questions keep their vectors, because a question is
 * embedded alone.
 *
 * <p>A FAILED line has its failed model calls in gata_llm_failures, written and deleted with the
 * line in the same transaction: a DONE line or a removed line takes them away.
 *
 * <p>The status is a {@link GenerationStatus}, bound by its code. The literals in the SQL below
 * ({@code 'DONE'}, {@code 'FAILED'}) are the same codes written out, because they are part of the
 * statement text rather than parameters.
 */
@Repository
public class ChunkContextRepository {

    /** A line copied from an earlier chunk of the document. */
    public record Reusable(String context, UUID sourceChunkId) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final LlmFailureRepository failures;

    public ChunkContextRepository(JdbcClient jdbc, JsonMapper json, LlmFailureRepository failures) {
        this.jdbc = jdbc;
        this.json = json;
        this.failures = failures;
    }

    /** The run's chunks in order, with their context rows; text tokens are counted by the caller. */
    public List<ContextPlan.Chunk> chunks(UUID runId, ToIntFunction<String> tokens) {
        return jdbc.sql("""
                        SELECT c.id, c.ordinal, c.section_no, c.kind, c.header, c.text,
                               x.base_header, x.status, x.context, x.model, x.prompt_version, x.created
                        FROM gata_chunks c
                        LEFT JOIN gata_chunk_contexts x ON x.chunk_id = c.id
                        WHERE c.ingestion_run_id = :runId
                        ORDER BY c.ordinal
                        """)
                .param("runId", runId)
                .query((rs, n) -> {
                    String status = rs.getString("status");
                    OffsetDateTime created = rs.getObject("created", OffsetDateTime.class);
                    ContextPlan.Stored stored = status == null ? null : new ContextPlan.Stored(rs.getString("base_header"),
                            GenerationStatus.valueOf(status), rs.getString("context"), rs.getString("model"), rs.getString("prompt_version"),
                            created == null ? null : created.toInstant());
                    String text = rs.getString("text");
                    return new ContextPlan.Chunk(rs.getObject("id", UUID.class), rs.getInt("ordinal"),
                            rs.getInt("section_no"), ChunkKind.valueOf(rs.getString("kind")), rs.getString("header"),
                            text, tokens.applyAsInt(text), stored);
                })
                .list();
    }

    /**
     * Lines of earlier chunks of the same document with the same base header and text, written by
     * this model and prompt version, newest first: a re-run of an unchanged document calls no model.
     */
    public Map<UUID, Reusable> reusable(UUID documentId, List<ContextPlan.Todo> todo, String model,
                                        String promptVersion) {
        Map<UUID, Reusable> out = new HashMap<>();
        if (todo.isEmpty()) {
            return out;
        }
        List<Map<String, Object>> rows = todo.stream().map(t -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("chunk_id", t.chunk().chunkId().toString());
            m.put("base_sha256", t.baseSha256());
            return m;
        }).toList();
        jdbc.sql("""
                        SELECT DISTINCT ON (t.chunk_id) t.chunk_id, x.context, x.chunk_id AS source
                        FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS t(chunk_id uuid, base_sha256 text)
                        JOIN gata_chunk_contexts x ON x.base_sha256 = t.base_sha256 AND x.chunk_id <> t.chunk_id
                        JOIN gata_chunks e ON e.id = x.chunk_id AND e.document_id = :documentId
                        WHERE x.status = 'DONE' AND x.model = :model AND x.prompt_version = :promptVersion
                        ORDER BY t.chunk_id, x.created DESC
                        """)
                .param("rows", json.writeValueAsString(rows))
                .param("documentId", documentId)
                .param("model", model)
                .param("promptVersion", promptVersion)
                .query((rs, n) -> Map.entry(rs.getObject("chunk_id", UUID.class),
                        new Reusable(rs.getString("context"), rs.getObject("source", UUID.class))))
                .list()
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    /**
     * Stores a chunk's line (or its failure), sets the chunk's header, and writes or clears the
     * chunk's failure records, in one transaction.
     *
     * @param header       the base header with the line, or the base header alone after a failure
     * @param headerTokens tokens of the new embedded text
     * @param item         the chunk as failure records name it
     * @param failedCalls  the calls that failed, for a FAILED line; ignored for a DONE one
     * @return whether the chunk's header changed (and its CONTENT vectors were deleted)
     */
    @Transactional
    public boolean store(UUID runId, ContextPlan.Todo todo, GenerationStatus status, @Nullable String context,
                         String model,
                         String promptVersion, @Nullable String error, @Nullable UUID reusedFrom, long durationMs,
                         @Nullable Integer outputTokens, String header, String embedSha256, int headerTokens,
                         ItemRef item, List<FailedCall> failedCalls) {
        jdbc.sql("""
                        INSERT INTO gata_chunk_contexts (chunk_id, ingestion_run_id, base_header, base_sha256, status,
                            context, model, prompt_version, error, reused_from, duration_ms, output_tokens)
                        VALUES (:chunkId, :runId, :baseHeader, :baseSha, :status, :context, :model, :promptVersion,
                                :error, :reusedFrom, :durationMs, :outputTokens)
                        ON CONFLICT (chunk_id) DO UPDATE
                            SET base_header = EXCLUDED.base_header, base_sha256 = EXCLUDED.base_sha256,
                                status = EXCLUDED.status, context = EXCLUDED.context, model = EXCLUDED.model,
                                prompt_version = EXCLUDED.prompt_version, error = EXCLUDED.error,
                                reused_from = EXCLUDED.reused_from, duration_ms = EXCLUDED.duration_ms,
                                output_tokens = EXCLUDED.output_tokens, created = now()
                        """)
                .param("chunkId", todo.chunk().chunkId())
                .param("runId", runId)
                .param("baseHeader", todo.baseHeader())
                .param("baseSha", todo.baseSha256())
                .param("status", status.code())
                .param("context", context)
                .param("model", model)
                .param("promptVersion", promptVersion)
                .param("error", error)
                .param("reusedFrom", reusedFrom)
                .param("durationMs", durationMs)
                .param("outputTokens", outputTokens)
                .update();
        if (status == GenerationStatus.FAILED) {
            failures.replace(runId, ChunkContextStepHandler.STEP, item, promptVersion, failedCalls);
        } else {
            failures.clear(runId, ChunkContextStepHandler.STEP, item.key());
        }
        return setHeader(todo.chunk().chunkId(), header, embedSha256, headerTokens);
    }

    /**
     * Removes a chunk's line: its header goes back to the base header, and the row and any failure
     * records are deleted.
     */
    @Transactional
    public boolean restore(ContextPlan.Chunk chunk, String embedSha256, int tokens) {
        jdbc.sql("DELETE FROM gata_chunk_contexts WHERE chunk_id = :id").param("id", chunk.chunkId()).update();
        failures.clearChunks(ChunkContextStepHandler.STEP, List.of(chunk.chunkId()));
        return setHeader(chunk.chunkId(), chunk.baseHeader(), embedSha256, tokens);
    }

    private boolean setHeader(UUID chunkId, String header, String embedSha256, int tokens) {
        int changed = jdbc.sql("""
                        UPDATE gata_chunks SET header = :header, embed_sha256 = :sha, token_count = :tokens
                        WHERE id = :id AND header IS DISTINCT FROM :header
                        """)
                .param("id", chunkId)
                .param("header", header)
                .param("sha", embedSha256)
                .param("tokens", tokens)
                .update();
        if (changed == 0) {
            return false;
        }
        jdbc.sql("DELETE FROM gata_chunk_embeddings WHERE chunk_id = :id AND variant = 'CONTENT'")
                .param("id", chunkId)
                .update();
        return true;
    }

    public long lines(UUID runId) {
        return jdbc.sql("SELECT count(*) FROM gata_chunk_contexts WHERE ingestion_run_id = :runId AND status = 'DONE'")
                .param("runId", runId).query(Long.class).single();
    }

    /** Chunks of the run whose line FAILED, the model's or one too long for the embedding model. */
    public long failedLines(UUID runId) {
        return jdbc.sql("SELECT count(*) FROM gata_chunk_contexts WHERE ingestion_run_id = :runId AND status = 'FAILED'")
                .param("runId", runId).query(Long.class).single();
    }

    /** The error of the run's first failed chunk, in document order; null when none failed. */
    public @Nullable String firstError(UUID runId) {
        return jdbc.sql("""
                        SELECT s.error
                        FROM gata_chunk_contexts s
                        JOIN gata_chunks c ON c.id = s.chunk_id
                        WHERE s.ingestion_run_id = :runId AND s.status = 'FAILED'
                        ORDER BY c.ordinal
                        LIMIT 1
                        """)
                .param("runId", runId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

}
