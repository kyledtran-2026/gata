package net.peaxy.gata.intake.llm.failure;

import com.fasterxml.jackson.annotation.JsonProperty;
import net.peaxy.gata.core.llm.LlmCall;
import net.peaxy.gata.core.llm.LlmCall.CapturedImage;
import net.peaxy.gata.intake.ingestion.step.Step;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * gata_llm_failures: the failed model calls of items that are still failed.
 *
 * <p><b>Writes</b> come from the steps, inside the transaction that stores the item's result, so
 * the table never disagrees with the item tables: {@link #replace} when an item fails (its rows
 * from an earlier attempt go), {@link #clear} when it succeeds.
 *
 * <p><b>Reads</b> serve the failure API. Nullable filters are cast in SQL ({@code CAST(:step AS
 * integer) IS NULL}), because Postgres cannot type a bare null parameter.
 *
 * <p>Steps are {@link Step}s in every signature and bound as their ids, the column's type. Item
 * types and kinds are bound as their codes and read back with {@code valueOf}, since each code is
 * its constant's name.
 */
@Repository
public class LlmFailureRepository {

    /** A failure without its request and response, for lists. */
    public record Summary(UUID id, UUID runId, Step step, ItemRef.Type itemType, String itemKey, String itemLabel,
                          @Nullable UUID chunkId, @Nullable Integer elementIndex, @Nullable Integer pageIdx,
                          int callNo, FailedCall.Kind kind, String error, String model, String promptVersion,
                          long durationMs, Instant created) {

        /** The step's code beside its id, which JSON writes as {@code step}. */
        @JsonProperty
        public String stepCode() {
            return step.code();
        }
    }

    /**
     * A failure in full.
     *
     * @param request  the body as sent, images as placeholders
     * @param images   placeholder -> {key, mimeType, bytes}
     * @param response the first choice as returned; null when nothing came back
     */
    public record Detail(Summary failure, String server, JsonNode request, JsonNode images,
                         @Nullable JsonNode response) {
    }

    private static final String COLUMNS = """
            f.id, f.ingestion_run_id, f.step, f.item_type, f.item_key, f.item_label, f.chunk_id, f.element_index,
            f.page_idx, f.call_no, f.kind, f.error, f.model, f.prompt_version, f.duration_ms, f.created""";

    private static final RowMapper<Summary> SUMMARY = (rs, n) -> new Summary(
            rs.getObject("id", UUID.class), rs.getObject("ingestion_run_id", UUID.class), Step.of(rs.getInt("step")),
            ItemRef.Type.valueOf(rs.getString("item_type")), rs.getString("item_key"), rs.getString("item_label"),
            rs.getObject("chunk_id", UUID.class), rs.getObject("element_index", Integer.class),
            rs.getObject("page_idx", Integer.class), rs.getInt("call_no"),
            FailedCall.Kind.valueOf(rs.getString("kind")), rs.getString("error"), rs.getString("model"),
            rs.getString("prompt_version"), rs.getLong("duration_ms"), rs.getTimestamp("created").toInstant());

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public LlmFailureRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // ---------------------------------------------------------------- writes

    /** {@link #replace(UUID, Step, ItemRef, String, List, Map)} for calls without images. */
    @Transactional
    public void replace(UUID runId, Step step, ItemRef item, String promptVersion, List<FailedCall> calls) {
        replace(runId, step, item, promptVersion, calls, Map.of());
    }

    /**
     * The item's failed calls of this attempt, in place of any it had: one row per call, numbered
     * in order from 1. With no calls (the failure never reached a model) the item has no rows.
     *
     * @param imageKeys object key of each image the calls sent, by SHA-256; an image missing here
     *                  is stored without a key, and the API reports it as not kept
     */
    @Transactional
    public void replace(UUID runId, Step step, ItemRef item, String promptVersion, List<FailedCall> calls,
                        Map<String, String> imageKeys) {
        clear(runId, step, item.key());
        for (int i = 0; i < calls.size(); i++) {
            FailedCall failed = calls.get(i);
            LlmCall call = failed.call();
            jdbc.sql("""
                            INSERT INTO gata_llm_failures (ingestion_run_id, step, item_type, item_key, item_label,
                                chunk_id, element_index, page_idx, call_no, kind, error, model, prompt_version, server,
                                request, images, response, duration_ms)
                            VALUES (:runId, :step, :itemType, :itemKey, :itemLabel, :chunkId, :elementIndex, :pageIdx,
                                :callNo, :kind, :error, :model, :promptVersion, :server, CAST(:request AS jsonb),
                                CAST(:images AS jsonb), CAST(:response AS jsonb), :durationMs)
                            """)
                    .param("runId", runId)
                    .param("step", step.id())
                    .param("itemType", item.type().code())
                    .param("itemKey", item.key())
                    .param("itemLabel", item.label())
                    .param("chunkId", item.chunkId())
                    .param("elementIndex", item.elementIndex())
                    .param("pageIdx", item.pageIdx())
                    .param("callNo", i + 1)
                    .param("kind", failed.kind().code())
                    .param("error", failed.error())
                    .param("model", model(call))
                    .param("promptVersion", promptVersion)
                    .param("server", call.server().toString())
                    .param("request", json.writeValueAsString(call.request()))
                    .param("images", json.writeValueAsString(images(call, imageKeys)))
                    .param("response", call.response() == null ? null : json.writeValueAsString(call.response()))
                    .param("durationMs", call.duration().toMillis())
                    .update();
        }
    }

    /** The item succeeded: its failure rows go. */
    public int clear(UUID runId, Step step, String itemKey) {
        return jdbc.sql("DELETE FROM gata_llm_failures WHERE ingestion_run_id = :runId AND step = :step AND item_key = :key")
                .param("runId", runId)
                .param("step", step.id())
                .param("key", itemKey)
                .update();
    }

    /** Items the step no longer processes (results deleted by a plan or a setting): their rows go. */
    public int clear(UUID runId, Step step, Collection<String> itemKeys) {
        if (itemKeys.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                        DELETE FROM gata_llm_failures
                        WHERE ingestion_run_id = :runId AND step = :step AND item_key = ANY (CAST(:keys AS text[]))
                        """)
                .param("runId", runId)
                .param("step", step.id())
                .param("keys", textArray(itemKeys))
                .update();
    }

    /**
     * Rows of CHUNK items of the step, by chunk id: chunk ids are unique across runs, so callers
     * that delete results by chunk need no run id.
     */
    public int clearChunks(Step step, Collection<UUID> chunkIds) {
        if (chunkIds.isEmpty()) {
            return 0;
        }
        return jdbc.sql("DELETE FROM gata_llm_failures WHERE step = :step AND chunk_id = ANY (CAST(:ids AS uuid[]))")
                .param("step", step.id())
                .param("ids", chunkIds.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}")))
                .update();
    }

    /** Rows of the step's items other than {@code keep}: the step deleted the results of every other item. */
    public int keepOnly(UUID runId, Step step, Collection<String> keep) {
        return jdbc.sql("""
                        DELETE FROM gata_llm_failures
                        WHERE ingestion_run_id = :runId AND step = :step
                          AND NOT (item_key = ANY (CAST(:keys AS text[])))
                        """)
                .param("runId", runId)
                .param("step", step.id())
                .param("keys", textArray(keep))
                .update();
    }

    /** Every row of the step for the run: the step's results were all deleted. */
    public int clearStep(UUID runId, Step step) {
        return jdbc.sql("DELETE FROM gata_llm_failures WHERE ingestion_run_id = :runId AND step = :step")
                .param("runId", runId)
                .param("step", step.id())
                .update();
    }

    // ---------------------------------------------------------------- reads

    /** The run's failures, oldest first, so an item's calls are in order. */
    public List<Summary> forRun(UUID runId, @Nullable Step step, FailedCall.@Nullable Kind kind) {
        return jdbc.sql("SELECT " + COLUMNS + """

                        FROM gata_llm_failures f
                        WHERE f.ingestion_run_id = :runId
                          AND (CAST(:step AS integer) IS NULL OR f.step = :step)
                          AND (CAST(:kind AS varchar) IS NULL OR f.kind = :kind)
                        ORDER BY f.id
                        """)
                .param("runId", runId)
                .param("step", id(step))
                .param("kind", code(kind))
                .query(SUMMARY)
                .list();
    }

    /**
     * Failures of every run of the project's documents, newest first.
     *
     * @param before only failures older than this one (its id), for the next page; null for the first
     */
    public List<Summary> forProject(UUID projectId, @Nullable Step step, FailedCall.@Nullable Kind kind,
                                    @Nullable String model, @Nullable UUID before, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + """

                        FROM gata_llm_failures f
                        JOIN gata_ingestion_runs r ON r.id = f.ingestion_run_id
                        JOIN gata_document_versions v ON v.id = r.version_id
                        JOIN gata_documents d ON d.id = v.document_id
                        WHERE d.project_id = :projectId
                          AND (CAST(:step AS integer) IS NULL OR f.step = :step)
                          AND (CAST(:kind AS varchar) IS NULL OR f.kind = :kind)
                          AND (CAST(:model AS varchar) IS NULL OR f.model = :model)
                          AND (CAST(:before AS uuid) IS NULL OR f.id < :before)
                        ORDER BY f.id DESC
                        LIMIT :limit
                        """)
                .param("projectId", projectId)
                .param("step", id(step))
                .param("kind", code(kind))
                .param("model", model)
                .param("before", before)
                .param("limit", limit)
                .query(SUMMARY)
                .list();
    }

    /** One failure of the run; empty when the id is unknown or belongs to another run. */
    public Optional<Detail> find(UUID runId, UUID failureId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        , f.server, f.request::text AS request, f.images::text AS images, f.response::text AS response
                        FROM gata_llm_failures f
                        WHERE f.id = :id AND f.ingestion_run_id = :runId
                        """)
                .param("id", failureId)
                .param("runId", runId)
                .query((rs, n) -> {
                    String response = rs.getString("response");
                    return new Detail(SUMMARY.mapRow(rs, n), rs.getString("server"), json.readTree(rs.getString("request")),
                            json.readTree(rs.getString("images")), response == null ? null : json.readTree(response));
                })
                .optional();
    }

    // ---------------------------------------------------------------- helpers

    /** The model the request named; what was sent, not what is configured now. */
    static String model(LlmCall call) {
        JsonNode model = call.request().get("model");
        return model != null && model.isString() ? model.asString() : "unknown";
    }

    /** placeholder -> {key, mimeType, bytes}; the key is null when the step did not say where the image is kept. */
    static Map<String, Map<String, Object>> images(LlmCall call, Map<String, String> imageKeys) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (CapturedImage image : call.images()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("key", imageKeys.get(image.sha256()));
            entry.put("mimeType", image.mimeType());
            entry.put("bytes", image.bytes());
            out.put(image.placeholder(), entry);
        }
        return out;
    }

    /** The step's id, or null for "every step". */
    private static @Nullable Integer id(@Nullable Step step) {
        return step == null ? null : step.id();
    }

    /** The kind's code, or null for "every kind". */
    private static @Nullable String code(FailedCall.@Nullable Kind kind) {
        return kind == null ? null : kind.code();
    }

    /** A Postgres text[] literal; each element quoted, with quotes and backslashes escaped. */
    private static String textArray(Collection<String> values) {
        return values.stream()
                .map(v -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(",", "{", "}"));
    }
}
