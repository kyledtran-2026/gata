package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.ingestion.model.DocumentStatus;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The fit step 400 recorded on the active runs of a project's documents, for the fit report.
 * One row per active document, so the report needs no query per document; the measures are on the
 * run, so no document is built again.
 */
@Repository
public class ExtractionFitRepository {

    /**
     * An active document's completed run and what step 400 recorded on it.
     *
     * @param completedAt   when the run completed
     * @param score         null when step 400 recorded none (an image, or a run completed before it recorded fit)
     * @param agreement     null when the document has nothing to measure it against, or no fit was recorded
     * @param profileId     the run's extraction profile; null when no step recorded one
     */
    public record FitRow(UUID documentId, String filename, UUID runId, @Nullable Instant completedAt,
                         @Nullable Double score, @Nullable Double agreement, @Nullable UUID profileId,
                         @Nullable String profileName, int profileVersion) {
    }

    private final JdbcClient jdbc;

    public ExtractionFitRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The project's active documents with a completed run, the most recently completed first.
     *
     * @param since only runs completed at or after this; null for all
     */
    public List<FitRow> rows(UUID projectId, @Nullable Instant since) {
        return jdbc.sql("""
                        SELECT d.id AS document_id, d.original_filename, r.id AS run_id, r.completed_at,
                               r.extraction_score, r.extraction_agreement,
                               p.id AS profile_id, p.name AS profile_name, p.version AS profile_version
                        FROM gata_documents d
                        JOIN gata_ingestion_runs r ON r.id = d.active_run_id
                        LEFT JOIN gata_extraction_profiles p ON p.id = r.extraction_profile_id
                        WHERE d.project_id = :projectId AND d.status = :active
                          AND (CAST(:since AS timestamptz) IS NULL OR r.completed_at >= CAST(:since AS timestamptz))
                        ORDER BY r.completed_at DESC NULLS LAST, d.id
                        """)
                .param("projectId", projectId)
                .param("active", DocumentStatus.ACTIVE.code())
                .param("since", since == null ? null : Timestamp.from(since))
                .query((rs, n) -> {
                    Timestamp completed = rs.getTimestamp("completed_at");
                    return new FitRow(rs.getObject("document_id", UUID.class), rs.getString("original_filename"),
                            rs.getObject("run_id", UUID.class), completed == null ? null : completed.toInstant(),
                            rs.getObject("extraction_score", Double.class),
                            rs.getObject("extraction_agreement", Double.class),
                            rs.getObject("profile_id", UUID.class), rs.getString("profile_name"),
                            rs.getInt("profile_version"));
                })
                .list();
    }
}
