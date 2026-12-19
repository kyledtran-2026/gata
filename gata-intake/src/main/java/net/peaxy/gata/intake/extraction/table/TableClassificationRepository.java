package net.peaxy.gata.intake.extraction.table;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.peaxy.gata.intake.ingestion.step.Step;

/** The reads table classification needs besides the content list: step 300's results and the source file. */
@Repository
public class TableClassificationRepository {

    /** The uploaded file a run processes. */
    public record SourceFile(String key, @Nullable String contentType) {

        public boolean isPdf() {
            return "application/pdf".equalsIgnoreCase(contentType) || key.toLowerCase().endsWith(".pdf");
        }
    }

    private final JdbcClient jdbc;

    public TableClassificationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Step 300's result per image element of the run. SKIPPED and FAILED rows have no kind and no callouts. */
    public Map<Integer, ImageHint> imageHints(UUID runId) {
        Map<Integer, ImageHint> hints = new HashMap<>();
        jdbc.sql("""
                        SELECT element_index, kind, coalesce(decorative, false) AS decorative,
                               coalesce(jsonb_array_length(labels), 0) AS callouts
                        FROM gata_images
                        WHERE ingestion_run_id = :runId
                        """)
                .param("runId", runId)
                .query(rs -> {
                    int index = rs.getInt("element_index");
                    hints.put(index, new ImageHint(index, rs.getString("kind"), rs.getBoolean("decorative"),
                            rs.getInt("callouts")));
                });
        return hints;
    }

    /**
     * Whether step 300 finished for the run. Without it an empty set of image results could mean
     * either "no images" or "not described yet".
     */
    public boolean imagesDescribed(UUID runId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM gata_ingestion_step_log
                                       WHERE run_id = :runId AND step = :describeImages AND status = 'DONE')
                        """)
                .param("runId", runId)
                .param("describeImages", Step.DESCRIBE_IMAGES.id())
                .query(Boolean.class)
                .single();
    }

    public Optional<SourceFile> source(UUID runId) {
        return jdbc.sql("""
                        SELECT v.source_key, v.content_type
                        FROM gata_ingestion_runs r
                        JOIN gata_document_versions v ON v.id = r.version_id
                        WHERE r.id = :runId
                        """)
                .param("runId", runId)
                .query((rs, n) -> new SourceFile(rs.getString("source_key"), rs.getString("content_type")))
                .optional();
    }
}
