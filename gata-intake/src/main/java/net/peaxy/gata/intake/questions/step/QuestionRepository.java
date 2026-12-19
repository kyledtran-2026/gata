package net.peaxy.gata.intake.questions.step;

import net.peaxy.gata.core.util.Hashes;
import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.chunking.GenerationStatus;
import net.peaxy.gata.intake.llm.failure.ItemRef;
import net.peaxy.gata.intake.llm.failure.LlmFailureRepository;
import net.peaxy.gata.intake.questions.QuestionGenerator;
import net.peaxy.gata.intake.questions.settings.QuestionSettings;
import net.peaxy.gata.intake.questions.step.QuestionPlan.StoredSet;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * SQL for step 600: gata_chunk_question_sets, gata_chunk_questions, and the run's recorded question
 * profile and settings. Deleting a set deletes its questions (foreign key) and their vectors
 * (trigger gata_chunk_questions_drop_vector), so no method here has to remember the vectors.
 *
 * <p>A FAILED set has its failed model calls in gata_llm_failures. They are written and deleted
 * with the set, in the same transaction, so a chunk has failure records exactly while its set is
 * FAILED.
 *
 * <p>A set's status is a {@link GenerationStatus}. The literals in the SQL below ({@code 'DONE'},
 * {@code 'FAILED'}) are its codes written out, because they are part of the statement text rather
 * than parameters.
 *
 * <p>Lists of ids are bound as one Postgres array literal and cast in SQL, as in
 * ChunkSearchRepository: a collection parameter would be expanded into one placeholder per id.
 */
@Repository
public class QuestionRepository {

    /**
     * What step 600 needs about its run.
     *
     * @param questionSettings the settings an earlier execution recorded; null before the first
     */
    public record RunInfo(UUID projectId, @Nullable UUID extractionProfileId, @Nullable UUID questionProfileId,
                          @Nullable QuestionSettings questionSettings) {
    }

    /** A chunk of the run, before its tokens are counted. */
    public record RunChunk(UUID chunkId, int ordinal, ChunkKind kind, String header, String text) {
    }

    /** How a run's sets stand after an attempt. */
    public record Totals(int sets, int done, int failed, int questions, int reused) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final LlmFailureRepository failures;

    public QuestionRepository(JdbcClient jdbc, JsonMapper json, LlmFailureRepository failures) {
        this.jdbc = jdbc;
        this.json = json;
        this.failures = failures;
    }

    public Optional<RunInfo> run(UUID runId) {
        return jdbc.sql("""
                        SELECT d.project_id, r.extraction_profile_id, r.question_profile_id,
                               r.question_settings::text AS question_settings
                        FROM gata_ingestion_runs r
                        JOIN gata_document_versions v ON v.id = r.version_id
                        JOIN gata_documents d ON d.id = v.document_id
                        WHERE r.id = :runId
                        """)
                .param("runId", runId)
                .query((rs, n) -> {
                    String settings = rs.getString("question_settings");
                    return new RunInfo(rs.getObject("project_id", UUID.class),
                            rs.getObject("extraction_profile_id", UUID.class), rs.getObject("question_profile_id", UUID.class),
                            settings == null ? null : json.readValue(settings, QuestionSettings.class));
                })
                .optional();
    }

    /** Records the question profile version the run's questions are written with; false if the lease is lost. */
    public boolean setRunQuestionProfile(UUID runId, String workerId, UUID profileId) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET question_profile_id = :profileId
                        WHERE id = :runId AND locked_by = :workerId AND step_status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param("workerId", workerId)
                .param("profileId", profileId)
                .update() == 1;
    }

    /**
     * Records the resolved question settings the run's sets are made with, so a retry or a FAILED
     * refresh uses the same counts even if the project's settings change in between; false if the
     * lease is lost.
     */
    public boolean setRunQuestionSettings(UUID runId, String workerId, QuestionSettings settings) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET question_settings = CAST(:settings AS jsonb)
                        WHERE id = :runId AND locked_by = :workerId AND step_status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param("workerId", workerId)
                .param("settings", json.writeValueAsString(settings))
                .update() == 1;
    }

    /** The run's chunks in document order. */
    public List<RunChunk> chunks(UUID runId) {
        return jdbc.sql("""
                        SELECT id, ordinal, kind, header, text
                        FROM gata_chunks
                        WHERE ingestion_run_id = :runId
                        ORDER BY ordinal
                        """)
                .param("runId", runId)
                .query((rs, n) -> new RunChunk(rs.getObject("id", UUID.class), rs.getInt("ordinal"),
                        ChunkKind.valueOf(rs.getString("kind")), rs.getString("header"), rs.getString("text")))
                .list();
    }

    /** The run's sets by chunk. */
    public Map<UUID, StoredSet> sets(UUID runId) {
        Map<UUID, StoredSet> out = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT chunk_id, status, requested, model, prompt_version, created
                        FROM gata_chunk_question_sets
                        WHERE ingestion_run_id = :runId
                        """)
                .param("runId", runId)
                .query((rs, n) -> {
                    Timestamp created = rs.getTimestamp("created");
                    return new StoredSet(rs.getObject("chunk_id", UUID.class), GenerationStatus.valueOf(rs.getString("status")),
                            rs.getInt("requested"), rs.getString("model"), rs.getString("prompt_version"),
                            created == null ? null : created.toInstant());
                })
                .list()
                .forEach(s -> out.put(s.chunkId(), s));
        return out;
    }

    /** Deletes the given sets, with their questions, question vectors and failure records. */
    @Transactional
    public int deleteSets(Collection<UUID> chunkIds) {
        if (chunkIds.isEmpty()) {
            return 0;
        }
        failures.clearChunks(QuestionStepHandler.STEP, chunkIds);
        return jdbc.sql("DELETE FROM gata_chunk_question_sets WHERE chunk_id = ANY (CAST(:ids AS uuid[]))")
                .param("ids", ids(chunkIds))
                .update();
    }

    /** Deletes every set of the run and its failure records: questions turned off for its extraction profile. */
    @Transactional
    public int deleteRunSets(UUID runId) {
        failures.clearStep(runId, QuestionStepHandler.STEP);
        return jdbc.sql("DELETE FROM gata_chunk_question_sets WHERE ingestion_run_id = :runId")
                .param("runId", runId)
                .update();
    }

    /**
     * Cuts DONE sets to their first questions, the most likely ones: each to the count given for its
     * chunk. The new count is recorded as asked for, so raising it later regenerates the set instead
     * of taking it as complete. One pair of statements per distinct count, so a run with three kinds
     * costs six statements, whatever the number of sets.
     */
    @Transactional
    public int trim(Map<UUID, Integer> counts) {
        int trimmed = 0;
        Map<Integer, List<UUID>> byCount = counts.entrySet().stream().collect(Collectors.groupingBy(Map.Entry::getValue,
                Collectors.mapping(Map.Entry::getKey, Collectors.toList())));
        for (Map.Entry<Integer, List<UUID>> group : byCount.entrySet()) {
            String ids = ids(group.getValue());
            int keep = group.getKey();
            jdbc.sql("DELETE FROM gata_chunk_questions WHERE chunk_id = ANY (CAST(:ids AS uuid[])) AND question_no > :keep")
                    .param("ids", ids)
                    .param("keep", keep)
                    .update();
            trimmed += jdbc.sql("""
                            UPDATE gata_chunk_question_sets
                            SET requested = :keep, generated = least(generated, :keep)
                            WHERE chunk_id = ANY (CAST(:ids AS uuid[])) AND status = 'DONE'
                            """)
                    .param("ids", ids)
                    .param("keep", keep)
                    .update();
        }
        return trimmed;
    }

    /**
     * Copies sets to the given chunks from an earlier chunk of the same document with the same text
     * (embed_sha256), written by the same model and prompt version and asked for at least
     * {@code count} questions; the newest when there are several. The copy keeps the first
     * {@code count} questions. Two statements in one transaction: the sets, then their questions.
     * Called once per count, since chunks of different kinds ask for different counts. A chunk
     * that receives a copy had no set, so it has no failure records to clear.
     *
     * @return chunks that received a set
     */
    @Transactional
    public List<UUID> copyReusable(UUID runId, Collection<UUID> chunkIds, int count, String model,
                                   String promptVersion, UUID profileId) {
        if (chunkIds.isEmpty()) {
            return List.of();
        }
        List<UUID> copied = jdbc.sql("""
                        INSERT INTO gata_chunk_question_sets (chunk_id, ingestion_run_id, status, question_profile_id,
                            requested, generated, model, prompt_version, reused_from)
                        SELECT DISTINCT ON (c.id) c.id, :runId, 'DONE', :profileId, :count,
                               least(s.generated, :count), s.model, s.prompt_version, s.chunk_id
                        FROM gata_chunks c
                        JOIN gata_chunks earlier
                          ON earlier.document_id = c.document_id
                         AND earlier.embed_sha256 = c.embed_sha256
                         AND earlier.id <> c.id
                        JOIN gata_chunk_question_sets s ON s.chunk_id = earlier.id
                        WHERE c.id = ANY (CAST(:ids AS uuid[]))
                          AND s.status = 'DONE' AND s.model = :model AND s.prompt_version = :promptVersion
                          AND s.requested >= :count
                          AND NOT EXISTS (SELECT 1 FROM gata_chunk_question_sets x WHERE x.chunk_id = c.id)
                        ORDER BY c.id, s.created DESC
                        RETURNING chunk_id
                        """)
                .param("runId", runId)
                .param("ids", ids(chunkIds))
                .param("count", count)
                .param("model", model)
                .param("promptVersion", promptVersion)
                .param("profileId", profileId)
                .query(UUID.class)
                .list();
        if (!copied.isEmpty()) {
            jdbc.sql("""
                            INSERT INTO gata_chunk_questions (chunk_id, question_no, question, question_sha256)
                            SELECT s.chunk_id, q.question_no, q.question, q.question_sha256
                            FROM gata_chunk_question_sets s
                            JOIN gata_chunk_questions q ON q.chunk_id = s.reused_from AND q.question_no <= :count
                            WHERE s.chunk_id = ANY (CAST(:ids AS uuid[]))
                            """)
                    .param("ids", ids(copied))
                    .param("count", count)
                    .update();
        }
        return new ArrayList<>(copied);
    }

    /**
     * Stores what the model gave for one chunk, replacing any set it has. One transaction, so a
     * set is never visible without its questions, and a FAILED set never without its failed calls.
     *
     * @param requested the count asked of the model for this chunk's kind
     * @param item      the chunk as failure records name it
     */
    @Transactional
    public void store(UUID runId, UUID chunkId, UUID profileId, int requested, QuestionGenerator.Outcome outcome,
                      ItemRef item) {
        deleteSets(List.of(chunkId));
        switch (outcome) {
            case QuestionGenerator.Result r -> {
                jdbc.sql("""
                                INSERT INTO gata_chunk_question_sets (chunk_id, ingestion_run_id, status,
                                    question_profile_id, requested, generated, model, prompt_version, duration_ms,
                                    prompt_tokens, output_tokens, reasoning_chars)
                                VALUES (:chunkId, :runId, 'DONE', :profileId, :requested, :generated, :model,
                                    :promptVersion, :durationMs, :promptTokens, :outputTokens, :reasoningChars)
                                """)
                        .param("chunkId", chunkId)
                        .param("runId", runId)
                        .param("profileId", profileId)
                        .param("requested", requested)
                        .param("generated", r.questions().size())
                        .param("model", r.model())
                        .param("promptVersion", r.promptVersion())
                        .param("durationMs", (int) Math.min(Integer.MAX_VALUE, r.durationMs()))
                        .param("promptTokens", r.promptTokens())
                        .param("outputTokens", r.outputTokens())
                        .param("reasoningChars", r.reasoningChars())
                        .update();
                for (int i = 0; i < r.questions().size(); i++) {
                    String q = r.questions().get(i);
                    jdbc.sql("""
                                    INSERT INTO gata_chunk_questions (chunk_id, question_no, question, question_sha256)
                                    VALUES (:chunkId, :no, :question, :sha)
                                    """)
                            .param("chunkId", chunkId)
                            .param("no", i + 1)
                            .param("question", q)
                            .param("sha", Hashes.sha256Hex(q))
                            .update();
                }
            }
            case QuestionGenerator.Failure f -> {
                jdbc.sql("""
                                INSERT INTO gata_chunk_question_sets (chunk_id, ingestion_run_id, status,
                                    question_profile_id, requested, generated, model, prompt_version, duration_ms,
                                    output_tokens, error)
                                VALUES (:chunkId, :runId, 'FAILED', :profileId, :requested, 0, :model, :promptVersion,
                                    :durationMs, :outputTokens, :error)
                                """)
                        .param("chunkId", chunkId)
                        .param("runId", runId)
                        .param("profileId", profileId)
                        .param("requested", requested)
                        .param("model", f.model())
                        .param("promptVersion", f.promptVersion())
                        .param("durationMs", (int) Math.min(Integer.MAX_VALUE, f.durationMs()))
                        .param("outputTokens", f.outputTokens())
                        .param("error", f.error())
                        .update();
                failures.replace(runId, QuestionStepHandler.STEP, item, f.promptVersion(), f.calls());
            }
        }
    }

    public Totals totals(UUID runId) {
        return jdbc.sql("""
                        SELECT count(*)                                      AS sets,
                               count(*) FILTER (WHERE status = 'DONE')       AS done,
                               count(*) FILTER (WHERE status = 'FAILED')     AS failed,
                               coalesce(sum(generated), 0)                   AS questions,
                               count(*) FILTER (WHERE reused_from IS NOT NULL) AS reused
                        FROM gata_chunk_question_sets
                        WHERE ingestion_run_id = :runId
                        """)
                .param("runId", runId)
                .query((rs, n) -> new Totals(rs.getInt("sets"), rs.getInt("done"), rs.getInt("failed"),
                        rs.getInt("questions"), rs.getInt("reused")))
                .single();
    }

    /** The error of the run's first failed chunk, in document order; null when none failed. */
    public @Nullable String firstError(UUID runId) {
        return jdbc.sql("""
                        SELECT s.error
                        FROM gata_chunk_question_sets s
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

    private static String ids(Collection<UUID> ids) {
        return ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
    }
}
