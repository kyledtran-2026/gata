package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.extraction.table.ReextractionTargets.Target;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import net.peaxy.gata.intake.llm.failure.ItemRef;
import net.peaxy.gata.intake.llm.failure.LlmFailureRepository;
import net.peaxy.gata.intake.version.AppVersion;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Reads and writes gata_table_extractions with JdbcClient.
 *
 * <p>Each page is written as soon as it is read, so a step that stops part way keeps what it paid
 * for. A page is keyed by run and element index; writing it again replaces the row.
 *
 * <p>A FAILED page has its failed model calls in gata_llm_failures under the same element
 * ({@link ItemRef#tablePage}), written in the transaction that stores the page: a read removes
 * them, a failure replaces them, and a page no longer selected takes them along.
 *
 * <p>Coded values are bound by {@link CodedValue#code()}. The literals in the SQL below
 * ({@code 'READ'}, {@code 'MISSING_ROWS'}) are the same codes written out, because they are part of
 * the statement text rather than parameters.
 */
@Repository
public class TableExtractionRepository {

    /** What step 310 got from a page (gata_table_extractions.status). */
    @Catalogued(name = "tablePageStatus", description = "Whether step 310 read a table page.",
            columns = "gata_table_extractions.status")
    public enum Status implements CodedValue {

        READ("Read",
                "The page's grid was read; step 320 puts its rows into the table."),
        FAILED("Failed",
                "Reading the page failed; the step tries it again when it runs again.");

        private final String label;
        private final String description;

        Status(String label, String description) {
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

    /** How a page was read (gata_table_extractions.method). */
    @Catalogued(name = "tableReadMethod", description = "How step 310 read a table page.",
            columns = "gata_table_extractions.method")
    public enum Method implements CodedValue {

        VISION("Vision model",
                "The vision model read the page's table image."),
        TEXT_LAYER("PDF text layer",
                "The characters of the source PDF were read by their position on the page.");

        private final String label;
        private final String description;

        Method(String label, String description) {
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

    private static final TypeReference<List<List<String>>> GRID = new TypeReference<>() {
    };

    /**
     * What an earlier attempt stored for a page.
     *
     * @param rows the grid when READ, else empty
     */
    public record Saved(String imageKey, Status status, List<List<String>> rows, @Nullable String model,
                        @Nullable String promptVersion, @Nullable Instant extractedAt) {
    }

    private static final String UPSERT = """
            INSERT INTO gata_table_extractions (ingestion_run_id, element_index, table_element_index, page_idx,
                reason, method, image_key, rotation, status, cells, row_count, column_count, illegible_cells,
                padded_rows, model, prompt_version, app_version, duration_ms, output_tokens, error, extracted_at)
            VALUES (:runId, :elementIndex, :tableElement, :pageIdx, :reason, :method, :imageKey, :rotation, :status,
                CAST(:cells AS jsonb), :rowCount, :columnCount, :illegible, :padded, :model, :promptVersion,
                :appVersion, :durationMs, :outputTokens, :error, now())
            ON CONFLICT (ingestion_run_id, element_index) DO UPDATE SET
                table_element_index = EXCLUDED.table_element_index, page_idx = EXCLUDED.page_idx,
                reason = EXCLUDED.reason, method = EXCLUDED.method, image_key = EXCLUDED.image_key,
                rotation = EXCLUDED.rotation, status = EXCLUDED.status, cells = EXCLUDED.cells,
                row_count = EXCLUDED.row_count, column_count = EXCLUDED.column_count,
                illegible_cells = EXCLUDED.illegible_cells, padded_rows = EXCLUDED.padded_rows,
                model = EXCLUDED.model, prompt_version = EXCLUDED.prompt_version,
                app_version = EXCLUDED.app_version, duration_ms = EXCLUDED.duration_ms,
                output_tokens = EXCLUDED.output_tokens, error = EXCLUDED.error, extracted_at = EXCLUDED.extracted_at
            """;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppVersion appVersion;
    private final LlmFailureRepository failures;

    public TableExtractionRepository(JdbcClient jdbc, JsonMapper json, AppVersion appVersion,
                                     LlmFailureRepository failures) {
        this.jdbc = jdbc;
        this.json = json;
        this.appVersion = appVersion;
        this.failures = failures;
    }

    /** The failure records' name for the page: its element, page, and the table's caption. */
    static ItemRef item(Target t) {
        return ItemRef.tablePage(t.part().elementIndex(), t.part().pageIdx(), TableReextractionStepHandler.item(t));
    }

    /** Every stored page of the run by element index. */
    public Map<Integer, Saved> existing(UUID runId) {
        Map<Integer, Saved> out = new HashMap<>();
        jdbc.sql("""
                        SELECT element_index, image_key, status, cells, model, prompt_version, extracted_at
                        FROM gata_table_extractions
                        WHERE ingestion_run_id = :runId
                        """)
                .param("runId", runId)
                .query(rs -> {
                    Status status = Status.valueOf(rs.getString("status"));
                    Timestamp at = rs.getTimestamp("extracted_at");
                    out.put(rs.getInt("element_index"), new Saved(rs.getString("image_key"), status,
                            status == Status.READ ? json.readValue(rs.getString("cells"), GRID) : List.of(),
                            rs.getString("model"), rs.getString("prompt_version"), at == null ? null : at.toInstant()));
                });
        return out;
    }

    /**
     * The grid of every READ page of the run by element index, for step 320. FAILED pages are left
     * out: their table stays without rows on that page.
     */
    public Map<Integer, List<List<String>>> grids(UUID runId) {
        Map<Integer, List<List<String>>> out = new HashMap<>();
        jdbc.sql("""
                        SELECT element_index, cells
                        FROM gata_table_extractions
                        WHERE ingestion_run_id = :runId AND status = 'READ'
                        """)
                .param("runId", runId)
                .query(rs -> {
                    out.put(rs.getInt("element_index"), json.readValue(rs.getString("cells"), GRID));
                });
        return out;
    }

    /** Deletes pages no longer selected, which happens when the classification or MinerU's output changed. */
    @Transactional
    public int deleteOthers(UUID runId, Collection<Integer> keep) {
        failures.keepOnly(runId, TableReextractionStepHandler.STEP, keep.stream().map(ItemRef::elementKey).toList());
        String indexes = keep.stream().map(String::valueOf).collect(Collectors.joining(",", "{", "}"));
        return jdbc.sql("""
                        DELETE FROM gata_table_extractions
                        WHERE ingestion_run_id = :runId
                          AND NOT (element_index = ANY (CAST(:keep AS integer[])))
                        """)
                .param("runId", runId)
                .param("keep", indexes)
                .update();
    }

    /** The page's grid, which ends any failure records it had. */
    @Transactional
    public void saveRead(UUID runId, Target t, Method method, String imageKey, int rotation,
                         TableImageReader.Outcome.Read r) {
        jdbc.sql(UPSERT).paramSource(base(runId, t, method, imageKey, rotation)
                        .addValue("status", Status.READ.code())
                        .addValue("cells", json.writeValueAsString(r.rows()))
                        .addValue("rowCount", r.rows().size())
                        .addValue("columnCount", r.columns())
                        .addValue("illegible", r.illegibleCells())
                        .addValue("padded", r.paddedRows())
                        .addValue("model", r.model())
                        .addValue("promptVersion", TableImageReader.PROMPT_VERSION)
                        .addValue("durationMs", r.durationMs(), Types.BIGINT)
                        .addValue("outputTokens", null, Types.INTEGER)
                        .addValue("error", null, Types.VARCHAR))
                .update();
        failures.clear(runId, TableReextractionStepHandler.STEP, item(t).key());
    }

    /**
     * A page that could not be read, with the calls that failed for it.
     *
     * @param model      model that was asked; null when no call was made (image missing or unreadable)
     * @param durationMs time the calls took; null when no call was made
     * @param calls      the failed calls, in order; empty when no call was made
     * @param imageKeys  object key of each image the calls sent, by SHA-256
     */
    @Transactional
    public void saveFailure(UUID runId, Target t, Method method, String imageKey, int rotation, String error,
                            @Nullable String model, @Nullable Long durationMs, @Nullable Integer outputTokens,
                            List<FailedCall> calls, Map<String, String> imageKeys) {
        jdbc.sql(UPSERT).paramSource(base(runId, t, method, imageKey, rotation)
                        .addValue("status", Status.FAILED.code())
                        .addValue("cells", "[]")
                        .addValue("rowCount", 0)
                        .addValue("columnCount", 0)
                        .addValue("illegible", 0)
                        .addValue("padded", 0)
                        .addValue("model", model, Types.VARCHAR)
                        .addValue("promptVersion", model == null ? null : TableImageReader.PROMPT_VERSION, Types.VARCHAR)
                        .addValue("durationMs", durationMs, Types.BIGINT)
                        .addValue("outputTokens", outputTokens, Types.INTEGER)
                        .addValue("error", error == null || error.isBlank() ? "unknown error" : error))
                .update();
        failures.replace(runId, TableReextractionStepHandler.STEP, item(t), TableImageReader.PROMPT_VERSION, calls,
                imageKeys);
    }

    /** The error of the run's first failed item, in document order; null when none failed. */
    public @Nullable String firstError(UUID runId) {
        return jdbc.sql("""
                        SELECT error FROM gata_table_extractions
                        WHERE ingestion_run_id = :runId AND status = 'FAILED'
                        ORDER BY element_index
                        LIMIT 1
                        """)
                .param("runId", runId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    /** Totals for the step log. */
    public Map<String, Object> summary(UUID runId) {
        return jdbc.sql("""
                        SELECT count(*)                                            AS pages,
                               count(*) FILTER (WHERE status = 'READ')             AS read,
                               count(*) FILTER (WHERE status = 'FAILED')           AS failed,
                               count(*) FILTER (WHERE reason = 'MISSING_ROWS')     AS missing_rows,
                               count(*) FILTER (WHERE reason = 'IMAGE_TABLE')      AS image_table,
                               count(*) FILTER (WHERE reason = 'UNRELIABLE')       AS unreliable,
                               count(DISTINCT table_element_index)                 AS tables,
                               coalesce(sum(row_count), 0)                         AS rows,
                               coalesce(sum(illegible_cells), 0)                   AS illegible_cells
                        FROM gata_table_extractions
                        WHERE ingestion_run_id = :runId
                        """)
                .param("runId", runId)
                .query()
                .singleRow();
    }

    private MapSqlParameterSource base(UUID runId, Target t, Method method, String imageKey, int rotation) {
        return new MapSqlParameterSource()
                .addValue("runId", runId)
                .addValue("elementIndex", t.part().elementIndex())
                .addValue("tableElement", t.tableElement())
                .addValue("pageIdx", t.part().pageIdx())
                .addValue("reason", t.reason().code())
                .addValue("method", method.code())
                .addValue("imageKey", imageKey)
                .addValue("rotation", rotation)
                .addValue("appVersion", appVersion.version());
    }
}