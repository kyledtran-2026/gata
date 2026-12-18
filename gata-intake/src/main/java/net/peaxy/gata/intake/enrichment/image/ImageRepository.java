package net.peaxy.gata.intake.enrichment.image;

import net.peaxy.gata.intake.version.AppVersion;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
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
 * Reads and writes gata_images with JdbcClient.
 *
 * <p>Every write is an upsert on (ingestion_run_id, element_index) and happens as soon as one image
 * is done, not at the end of the step. If the step stops part way (model server down, worker
 * restart), the next attempt keeps what was already described instead of paying for those model
 * calls again.
 *
 * <p>A description is stored with what wrote it: the model, the prompt version
 * ({@link ImageDescriber#PROMPT_VERSION}), the GATA build, and the time, so a refresh can tell an
 * outdated description from a current one. A failed model answer is stored with the model, the
 * time the calls took, and the tokens the last one generated, so the cost of failures shows.
 *
 * <p>A copy ({@link #copy}) takes another element's result: the same image file used again, or a
 * different file of the same small icon (see {@link ImageFingerprint}). It keeps its own image file,
 * so a later attempt recognizes it.
 */
@Repository
public class ImageRepository {

    public enum Status { DESCRIBED, SKIPPED, FAILED }

    /**
     * What an earlier attempt stored for an element.
     *
     * @param model         model that wrote the description; null when not described
     * @param promptVersion prompt version it was written with; null when not described
     * @param describedAt   when it was written; null when not described
     */
    public record Saved(String imageKey, Status status, @Nullable String model, @Nullable String promptVersion,
                        @Nullable Instant describedAt) {
    }

    private static final String COLUMNS = """
            ingestion_run_id, element_index, image_key, page_idx, bbox, caption, footnote, section_path,
            status, skip_reason, width, height, kind, decorative, title, description, visible_text, labels,
            model, duration_ms, copied_from_index, error, prompt_version, app_version, described_at,
            output_tokens""";

    /** The update half of every upsert: the new row replaces the old one entirely. */
    private static final String ON_CONFLICT = """
            ON CONFLICT (ingestion_run_id, element_index) DO UPDATE SET
                image_key = EXCLUDED.image_key, page_idx = EXCLUDED.page_idx, bbox = EXCLUDED.bbox,
                caption = EXCLUDED.caption, footnote = EXCLUDED.footnote, section_path = EXCLUDED.section_path,
                status = EXCLUDED.status, skip_reason = EXCLUDED.skip_reason, width = EXCLUDED.width,
                height = EXCLUDED.height, kind = EXCLUDED.kind, decorative = EXCLUDED.decorative,
                title = EXCLUDED.title, description = EXCLUDED.description, visible_text = EXCLUDED.visible_text,
                labels = EXCLUDED.labels, model = EXCLUDED.model, duration_ms = EXCLUDED.duration_ms,
                copied_from_index = EXCLUDED.copied_from_index, error = EXCLUDED.error,
                prompt_version = EXCLUDED.prompt_version, app_version = EXCLUDED.app_version,
                described_at = EXCLUDED.described_at, output_tokens = EXCLUDED.output_tokens""";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppVersion appVersion;

    public ImageRepository(JdbcClient jdbc, JsonMapper json, AppVersion appVersion) {
        this.jdbc = jdbc;
        this.json = json;
        this.appVersion = appVersion;
    }

    public Map<Integer, Saved> existing(UUID runId) {
        Map<Integer, Saved> saved = new HashMap<>();
        jdbc.sql("""
                        SELECT element_index, image_key, status, model, prompt_version, described_at
                        FROM gata_images
                        WHERE ingestion_run_id = :runId
                        """)
                .param("runId", runId)
                .query(rs -> {
                    Timestamp at = rs.getTimestamp("described_at");
                    saved.put(rs.getInt("element_index"), new Saved(rs.getString("image_key"),
                            Status.valueOf(rs.getString("status")), rs.getString("model"),
                            rs.getString("prompt_version"), at == null ? null : at.toInstant()));
                });
        return saved;
    }

    /**
     * Deletes rows for elements that are no longer in the content list, which happens when step 200
     * ran again and MinerU produced different output.
     */
    public int deleteOthers(UUID runId, Collection<Integer> keep) {
        String indexes = keep.stream().map(String::valueOf).collect(Collectors.joining(",", "{", "}"));
        return jdbc.sql("""
                        DELETE FROM gata_images
                        WHERE ingestion_run_id = :runId
                          AND NOT (element_index = ANY (CAST(:keep AS integer[])))
                        """)
                .param("runId", runId)
                .param("keep", indexes)
                .update();
    }

    public void saveOutcome(UUID runId, ImageElement e, ImageOutcome outcome) {
        MapSqlParameterSource p = location(runId, e);
        ImageSize size = outcome.size();
        p.addValue("width", size == null ? null : size.width(), Types.INTEGER);
        p.addValue("height", size == null ? null : size.height(), Types.INTEGER);
        switch (outcome) {
            case ImageOutcome.Described d -> {
                ImageDescription desc = d.description();
                p.addValue("status", Status.DESCRIBED.name());
                p.addValue("skipReason", null, Types.VARCHAR);
                p.addValue("kind", desc.kind().name());
                p.addValue("decorative", desc.decorative(), Types.BOOLEAN);
                p.addValue("title", desc.title());
                p.addValue("description", desc.description());
                p.addValue("visibleText", desc.visibleText());
                p.addValue("labels", json.writeValueAsString(desc.labels()));
                p.addValue("model", d.model());
                p.addValue("durationMs", d.durationMs(), Types.BIGINT);
                p.addValue("outputTokens", null, Types.INTEGER); // recorded only for failed answers
                p.addValue("promptVersion", ImageDescriber.PROMPT_VERSION);
                p.addValue("appVersion", appVersion.version());
                p.addValue("error", null, Types.VARCHAR);
            }
            case ImageOutcome.Skipped s -> {
                noDescription(p);
                p.addValue("status", Status.SKIPPED.name());
                p.addValue("skipReason", s.reason().name());
                p.addValue("error", null, Types.VARCHAR);
            }
            case ImageOutcome.Failed f -> {
                noDescription(p);
                p.addValue("status", Status.FAILED.name());
                p.addValue("skipReason", null, Types.VARCHAR);
                p.addValue("model", f.model());
                p.addValue("durationMs", f.durationMs(), Types.BIGINT);
                p.addValue("outputTokens", f.outputTokens(), Types.INTEGER);
                p.addValue("error", f.error() == null || f.error().isBlank() ? "unknown error" : f.error());
            }
        }
        upsert(p);
    }

    public void saveFailure(UUID runId, ImageElement e, String error) {
        MapSqlParameterSource p = location(runId, e);
        noDescription(p);
        p.addValue("width", null, Types.INTEGER);
        p.addValue("height", null, Types.INTEGER);
        p.addValue("status", Status.FAILED.name());
        p.addValue("skipReason", null, Types.VARCHAR);
        p.addValue("error", error == null || error.isBlank() ? "unknown error" : error);
        upsert(p);
    }

    /**
     * Stores {@code e} with the result of the element {@code fromIndex}, which uses the same image
     * file or a file of the same icon. Copied in SQL from the stored row, so it works whether that
     * element was described in this attempt or an earlier one. The image file and location columns
     * are e's own; what wrote the description is copied with it.
     */
    public void copy(UUID runId, int fromIndex, ImageElement e) {
        MapSqlParameterSource p = location(runId, e);
        p.addValue("fromIndex", fromIndex);
        jdbc.sql("INSERT INTO gata_images (" + COLUMNS + ")\n" + """
                        SELECT ingestion_run_id, :elementIndex, :imageKey, :pageIdx, CAST(:bbox AS jsonb), :caption,
                               :footnote, :sectionPath, status, skip_reason, width, height, kind, decorative, title,
                               description, visible_text, labels, model, CAST(NULL AS bigint), element_index, error,
                               prompt_version, app_version, described_at, CAST(NULL AS integer)
                        FROM gata_images
                        WHERE ingestion_run_id = :runId AND element_index = :fromIndex
                        """ + ON_CONFLICT)
                .paramSource(p)
                .update();
    }

    /** Totals for the step log. */
    public Map<String, Object> summary(UUID runId) {
        return jdbc.sql("""
                        SELECT count(*) FILTER (WHERE status = 'DESCRIBED')         AS described,
                               count(*) FILTER (WHERE status = 'SKIPPED')           AS skipped,
                               count(*) FILTER (WHERE status = 'FAILED')            AS failed,
                               count(*) FILTER (WHERE decorative)                   AS decorative,
                               count(*) FILTER (WHERE copied_from_index IS NOT NULL) AS copied
                        FROM gata_images
                        WHERE ingestion_run_id = :runId
                        """)
                .param("runId", runId)
                .query()
                .singleRow();
    }

    // ---------------------------------------------------------------- helpers

    /** described_at is set by the database, only for a description, so it is the database's clock. */
    private void upsert(MapSqlParameterSource p) {
        jdbc.sql("INSERT INTO gata_images (" + COLUMNS + ")\n" + """
                        VALUES (:runId, :elementIndex, :imageKey, :pageIdx, CAST(:bbox AS jsonb), :caption, :footnote,
                                :sectionPath, :status, :skipReason, :width, :height, :kind, :decorative, :title,
                                :description, :visibleText, CAST(:labels AS jsonb), :model, :durationMs, NULL, :error,
                                :promptVersion, :appVersion,
                                CASE WHEN CAST(:status AS varchar) = 'DESCRIBED' THEN now() END, :outputTokens)
                        """ + ON_CONFLICT)
                .paramSource(p)
                .update();
    }

    /** Columns that describe where the image is. Nullable values carry their SQL type, so a null binds cleanly. */
    private MapSqlParameterSource location(UUID runId, ImageElement e) {
        return new MapSqlParameterSource()
                .addValue("runId", runId)
                .addValue("elementIndex", e.elementIndex())
                .addValue("imageKey", e.imageKey())
                .addValue("pageIdx", e.pageIdx(), Types.INTEGER)
                .addValue("bbox", jsonOrNull(e.bbox()), Types.VARCHAR)
                .addValue("caption", e.caption(), Types.VARCHAR)
                .addValue("footnote", e.footnote(), Types.VARCHAR)
                .addValue("sectionPath", e.sectionPath(), Types.VARCHAR);
    }

    private static void noDescription(MapSqlParameterSource p) {
        p.addValue("kind", null, Types.VARCHAR);
        p.addValue("decorative", null, Types.BOOLEAN);
        p.addValue("title", null, Types.VARCHAR);
        p.addValue("description", null, Types.VARCHAR);
        p.addValue("visibleText", null, Types.VARCHAR);
        p.addValue("labels", "[]");
        p.addValue("model", null, Types.VARCHAR);
        p.addValue("durationMs", null, Types.BIGINT);
        p.addValue("promptVersion", null, Types.VARCHAR);
        p.addValue("appVersion", null, Types.VARCHAR);
        p.addValue("outputTokens", null, Types.INTEGER);
    }

    private @Nullable String jsonOrNull(@Nullable List<Double> values) {
        return values == null ? null : json.writeValueAsString(values);
    }
}
