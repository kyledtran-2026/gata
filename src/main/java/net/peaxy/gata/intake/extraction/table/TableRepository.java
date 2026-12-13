package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.table.NormalizedTable.TableIssue;
import net.peaxy.gata.intake.version.AppVersion;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Reads and writes gata_tables and gata_table_rows with JdbcClient.
 *
 * <p>Each table is written as soon as it is normalized, and each description as soon as the model
 * answers. If the step stops part way (model server down, worker restart), the next attempt keeps
 * every description whose table content is unchanged ({@code content_sha256}) instead of paying for
 * those model calls again. Rows are cheap to rebuild, so they are replaced on every attempt.
 *
 * <p>A description is stored with what wrote it: the model, the prompt version
 * ({@link TableDescriber#PROMPT_VERSION}), the GATA build, and the time, so a refresh can tell an
 * outdated description from a current one. A failed model answer is stored with the model, the
 * time the calls took, and the tokens the last one generated, so the cost of failures shows.
 */
@Repository
public class TableRepository {

    public enum Status { PENDING, DESCRIBED, SKIPPED, FAILED }

    public enum SkipReason {
        /** DRAWING, LAYOUT, or IMAGE_TABLE: not described as a table of its own. */
        NOT_A_DATA_TABLE,
        /** REAL_INCOMPLETE: described once the missing pages are re-extracted. */
        INCOMPLETE,
        /** Classified as real but MinerU gave no rows. */
        NO_ROWS,
        /**
         * MinerU fused the header into one cell ({@link TableIssue.CollapsedHeader}): without column
         * names the model would describe garbage. Described once the table is re-extracted.
         */
        HEADER_COLLAPSED
    }

    /**
     * What an earlier attempt stored for a table.
     *
     * @param model         model that wrote the description; null when not described
     * @param promptVersion prompt version it was written with; null when not described
     * @param describedAt   when it was written; null when not described
     */
    public record Saved(UUID id, String contentSha256, Status status, @Nullable String model,
                        @Nullable String promptVersion, @Nullable Instant describedAt) {
    }

    /**
     * One table as step 27 stores it.
     *
     * @param elementIndexes element index of each part, first part first
     * @param label          "Table 7-83" or "Figure 2-57" from the caption; null when it has none
     * @param figureElement  the drawing a DRAWING table belongs to: on the same page, or found by its
     *                       figure label and sheet
     * @param grid           the normalized table; empty for an image table
     * @param contentSha256  hash of what a description is written from
     */
    public record NewTable(List<Integer> elementIndexes, TableCategory category, @Nullable String label,
                           @Nullable String caption, @Nullable String sectionPath, int firstPageIdx, int lastPageIdx,
                           List<String> pageLabels, @Nullable Integer figureElement, NormalizedTable grid,
                           String contentSha256) {

        public NewTable {
            elementIndexes = List.copyOf(elementIndexes);
            pageLabels = List.copyOf(pageLabels);
        }

        public int elementIndex() {
            return elementIndexes.getFirst();
        }
    }

    /** What happens to the description columns when a table is written. */
    public sealed interface DescriptionPlan {
        /** The stored description matches the content: leave it. */
        record Keep() implements DescriptionPlan {
        }

        /** Clear it; the step describes the table next. */
        record Pending() implements DescriptionPlan {
        }

        record Skip(SkipReason reason) implements DescriptionPlan {
        }
    }

    private static final String STRUCTURE_COLUMNS = """
            ingestion_run_id, element_index, element_indexes, category, label, caption, section_path,
            first_page_idx, last_page_idx, page_labels, figure_element_index, columns, header_rows,
            titles, row_count, removed_rows, issues, reliable, pages_exact, content_sha256""";

    private static final String STRUCTURE_VALUES = """
            :runId, :elementIndex, CAST(:elementIndexes AS integer[]), :category, :label, :caption,
            :sectionPath, :firstPageIdx, :lastPageIdx, CAST(:pageLabels AS text[]), :figureElement,
            CAST(:columns AS jsonb), CAST(:headerRows AS jsonb), CAST(:titles AS jsonb), :rowCount, :removedRows,
            CAST(:issues AS jsonb), :reliable, :pagesExact, :sha""";

    private static final String STRUCTURE_UPDATE = """
            element_indexes = EXCLUDED.element_indexes, category = EXCLUDED.category, label = EXCLUDED.label,
            caption = EXCLUDED.caption, section_path = EXCLUDED.section_path,
            first_page_idx = EXCLUDED.first_page_idx, last_page_idx = EXCLUDED.last_page_idx,
            page_labels = EXCLUDED.page_labels, figure_element_index = EXCLUDED.figure_element_index,
            columns = EXCLUDED.columns, header_rows = EXCLUDED.header_rows, titles = EXCLUDED.titles,
            row_count = EXCLUDED.row_count,
            removed_rows = EXCLUDED.removed_rows, issues = EXCLUDED.issues, reliable = EXCLUDED.reliable,
            pages_exact = EXCLUDED.pages_exact, content_sha256 = EXCLUDED.content_sha256""";

    private static final String DESCRIPTION_RESET = """
            description_status = EXCLUDED.description_status, skip_reason = EXCLUDED.skip_reason,
            kind = NULL, title = NULL, purpose = NULL, summary = NULL, column_notes = '[]'::jsonb,
            key_terms = '[]'::jsonb, model = NULL, duration_ms = NULL, error = NULL, prompt_version = NULL,
            app_version = NULL, described_at = NULL, output_tokens = NULL""";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppVersion appVersion;

    public TableRepository(JdbcClient jdbc, JsonMapper json, AppVersion appVersion) {
        this.jdbc = jdbc;
        this.json = json;
        this.appVersion = appVersion;
    }

    public Map<Integer, Saved> existing(UUID runId) {
        Map<Integer, Saved> saved = new HashMap<>();
        jdbc.sql("""
                        SELECT id, element_index, content_sha256, description_status, model, prompt_version,
                               described_at
                        FROM gata_tables
                        WHERE ingestion_run_id = :runId
                        """)
                .param("runId", runId)
                .query(rs -> {
                    Timestamp at = rs.getTimestamp("described_at");
                    saved.put(rs.getInt("element_index"), new Saved(rs.getObject("id", UUID.class),
                            rs.getString("content_sha256"), Status.valueOf(rs.getString("description_status")),
                            rs.getString("model"), rs.getString("prompt_version"), at == null ? null : at.toInstant()));
                });
        return saved;
    }

    /** Deletes tables no longer found, which happens when step 20 ran again or the rules changed. */
    public int deleteOthers(UUID runId, Collection<Integer> keep) {
        String indexes = keep.stream().map(String::valueOf).collect(Collectors.joining(",", "{", "}"));
        return jdbc.sql("""
                        DELETE FROM gata_tables
                        WHERE ingestion_run_id = :runId
                          AND NOT (element_index = ANY (CAST(:keep AS integer[])))
                        """)
                .param("runId", runId)
                .param("keep", indexes)
                .update();
    }

    /** Writes the table and replaces its rows, in one transaction so a reader never sees half of it. */
    @Transactional
    public UUID save(UUID runId, NewTable t, DescriptionPlan plan) {
        MapSqlParameterSource p = structure(runId, t);
        String sql = switch (plan) {
            case DescriptionPlan.Keep k -> "INSERT INTO gata_tables (" + STRUCTURE_COLUMNS + ", description_status)\n"
                    + "VALUES (" + STRUCTURE_VALUES + ", 'PENDING')\n"
                    + "ON CONFLICT (ingestion_run_id, element_index) DO UPDATE SET " + STRUCTURE_UPDATE
                    + "\nRETURNING id";
            case DescriptionPlan.Pending pending -> {
                p.addValue("status", Status.PENDING.name());
                p.addValue("skipReason", null, Types.VARCHAR);
                yield withDescriptionReset();
            }
            case DescriptionPlan.Skip s -> {
                p.addValue("status", Status.SKIPPED.name());
                p.addValue("skipReason", s.reason().name());
                yield withDescriptionReset();
            }
        };
        UUID id = jdbc.sql(sql).paramSource(p).query(UUID.class).single();
        jdbc.sql("DELETE FROM gata_table_rows WHERE table_id = :id").param("id", id).update();
        if (!t.grid().rows().isEmpty()) {
            jdbc.sql("""
                            INSERT INTO gata_table_rows (table_id, row_no, page_idx, cells)
                            SELECT :id, r.row_no, r.page_idx, r.cells
                            FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS r(row_no integer, page_idx integer, cells jsonb)
                            """)
                    .param("id", id)
                    .param("rows", json.writeValueAsString(t.grid().rows().stream()
                            .map(r -> {
                                Map<String, Object> m = new LinkedHashMap<>();
                                m.put("row_no", r.rowNo());
                                m.put("page_idx", r.pageIdx());
                                m.put("cells", r.cells());
                                return m;
                            })
                            .toList()))
                    .update();
        }
        return id;
    }

    public void saveDescription(UUID tableId, TableDescriber.Result result) {
        TableDescription d = result.description();
        jdbc.sql("""
                        UPDATE gata_tables
                        SET description_status = 'DESCRIBED', skip_reason = NULL, kind = :kind, title = :title,
                            purpose = :purpose, summary = :summary, column_notes = CAST(:columns AS jsonb),
                            key_terms = CAST(:keyTerms AS jsonb), model = :model, duration_ms = :durationMs,
                            error = NULL, prompt_version = :promptVersion, app_version = :appVersion,
                            described_at = now(), output_tokens = NULL
                        WHERE id = :id
                        """)
                .param("id", tableId)
                .param("kind", d.kind().name())
                .param("title", d.title())
                .param("purpose", d.purpose())
                .param("summary", d.summary())
                .param("columns", json.writeValueAsString(d.columns()))
                .param("keyTerms", json.writeValueAsString(d.keyTerms()))
                .param("model", result.model())
                .param("durationMs", result.durationMs())
                .param("promptVersion", TableDescriber.PROMPT_VERSION)
                .param("appVersion", appVersion.version())
                .update();
    }

    /** A failure without a model answer, such as a table the describer refused. */
    public void saveFailure(UUID tableId, @Nullable String error) {
        jdbc.sql("""
                        UPDATE gata_tables
                        SET description_status = 'FAILED', error = :error
                        WHERE id = :id
                        """)
                .param("id", tableId)
                .param("error", error == null || error.isBlank() ? "unknown error" : error)
                .update();
    }

    /** A model answer that could not be used, with what it cost. */
    public void saveFailure(UUID tableId, TableDescriber.Failure failure) {
        jdbc.sql("""
                        UPDATE gata_tables
                        SET description_status = 'FAILED', error = :error, model = :model,
                            duration_ms = :durationMs, output_tokens = :outputTokens
                        WHERE id = :id
                        """)
                .paramSource(new MapSqlParameterSource()
                        .addValue("id", tableId)
                        .addValue("error", failure.error() == null || failure.error().isBlank()
                                ? "unknown error" : failure.error())
                        .addValue("model", failure.model())
                        .addValue("durationMs", failure.durationMs(), Types.BIGINT)
                        .addValue("outputTokens", failure.outputTokens(), Types.INTEGER))
                .update();
    }

    /** Totals for the step log. */
    public Map<String, Object> summary(UUID runId) {
        return jdbc.sql("""
                        SELECT count(*)                                                AS tables,
                               coalesce(sum(row_count), 0)                             AS rows,
                               count(*) FILTER (WHERE category = 'REAL_COMPLETE')      AS real_complete,
                               count(*) FILTER (WHERE category = 'REAL_INCOMPLETE')    AS real_incomplete,
                               count(*) FILTER (WHERE category = 'DRAWING')            AS drawing,
                               count(*) FILTER (WHERE category = 'LAYOUT')             AS layout,
                               count(*) FILTER (WHERE category = 'IMAGE_TABLE')        AS image_table,
                               count(*) FILTER (WHERE NOT reliable)                    AS unreliable,
                               count(*) FILTER (WHERE description_status = 'DESCRIBED') AS described,
                               count(*) FILTER (WHERE description_status = 'SKIPPED')   AS skipped,
                               count(*) FILTER (WHERE description_status = 'FAILED')    AS failed
                        FROM gata_tables
                        WHERE ingestion_run_id = :runId
                        """)
                .param("runId", runId)
                .query()
                .singleRow();
    }

    // ---------------------------------------------------------------- helpers

    private static String withDescriptionReset() {
        return "INSERT INTO gata_tables (" + STRUCTURE_COLUMNS + ", description_status, skip_reason)\n"
                + "VALUES (" + STRUCTURE_VALUES + ", :status, :skipReason)\n"
                + "ON CONFLICT (ingestion_run_id, element_index) DO UPDATE SET " + STRUCTURE_UPDATE + ",\n"
                + DESCRIPTION_RESET + "\nRETURNING id";
    }

    /** Nullable values carry their SQL type, so a null binds cleanly. */
    private MapSqlParameterSource structure(UUID runId, NewTable t) {
        NormalizedTable g = t.grid();
        return new MapSqlParameterSource()
                .addValue("runId", runId)
                .addValue("elementIndex", t.elementIndex())
                .addValue("elementIndexes", t.elementIndexes().stream().map(String::valueOf)
                        .collect(Collectors.joining(",", "{", "}")))
                .addValue("category", t.category().name())
                .addValue("label", t.label(), Types.VARCHAR)
                .addValue("caption", t.caption(), Types.VARCHAR)
                .addValue("sectionPath", t.sectionPath(), Types.VARCHAR)
                .addValue("firstPageIdx", t.firstPageIdx())
                .addValue("lastPageIdx", t.lastPageIdx())
                .addValue("pageLabels", textArray(t.pageLabels()))
                .addValue("figureElement", t.figureElement(), Types.INTEGER)
                .addValue("columns", json.writeValueAsString(g.columns()))
                .addValue("headerRows", json.writeValueAsString(g.headerRows()))
                .addValue("titles", json.writeValueAsString(g.titles()))
                .addValue("rowCount", g.rows().size())
                .addValue("removedRows", g.removedRows())
                .addValue("issues", json.writeValueAsString(g.issues().stream().map(TableRepository::issue).toList()))
                .addValue("reliable", g.reliable())
                .addValue("pagesExact", g.pagesExact())
                .addValue("sha", t.contentSha256());
    }

    /** One issue as a JSON object with its type, so readers can filter without knowing the Java types. */
    static Map<String, Object> issue(TableIssue issue) {
        Map<String, Object> m = new LinkedHashMap<>();
        switch (issue) {
            case TableIssue.ColumnMismatch c -> {
                m.put("type", "ColumnMismatch");
                m.put("pageIdx", c.pageIdx());
                m.put("expected", c.expected());
                m.put("found", c.found());
            }
            case TableIssue.SplitRowJoined s -> {
                m.put("type", "SplitRowJoined");
                m.put("pageIdx", s.pageIdx());
                m.put("rowNo", s.rowNo());
            }
            case TableIssue.GroupValueCarried g -> {
                m.put("type", "GroupValueCarried");
                m.put("pageIdx", g.pageIdx());
                m.put("rowNo", g.rowNo());
                m.put("column", g.column());
            }
            case TableIssue.CollapsedHeader h -> {
                m.put("type", "CollapsedHeader");
                m.put("pageIdx", h.pageIdx());
                m.put("column", h.column());
                m.put("length", h.length());
            }
        }
        return m;
    }

    /** A Postgres text[] literal; every element quoted, so commas and braces in labels are safe. */
    static String textArray(List<String> values) {
        return values.stream()
                .map(v -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(",", "{", "}"));
    }
}
