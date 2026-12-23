package net.peaxy.gata.intake.ingestion.settings;

import net.peaxy.gata.intake.extraction.language.ProjectLanguage;
import net.peaxy.gata.intake.ingestion.step.Step;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * SQL for gata_project_ingestion_settings, gata_project_extraction_profiles, a document's profile,
 * and the project's run counts.
 */
@Repository
public class IngestionSettingsRepository {

    /** A project's settings: no hold and no candidates when the project has no rows. */
    public record Settings(@Nullable Step holdAfterStep, List<UUID> candidateProfileIds) {
        public Settings {
            candidateProfileIds = List.copyOf(candidateProfileIds);
        }
    }

    /** An active document with its project's customer, which decides the profiles it may use. */
    public record DocumentRef(UUID documentId, UUID projectId, UUID customerId, @Nullable UUID profileId) {
    }

    /** States of each document's latest run. */
    public record RunCounts(int held, int inProgress, int failed, int completed) {
    }

    private final JdbcClient jdbc;

    public IngestionSettingsRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Settings find(UUID projectId) {
        Step hold = jdbc.sql("SELECT hold_after_step FROM gata_project_ingestion_settings WHERE project_id = :projectId")
                .param("projectId", projectId)
                .query((rs, n) -> rs.getObject("hold_after_step", Integer.class))
                .optional()
                .map(Step::of)
                .orElse(null);
        List<UUID> candidates = jdbc.sql("""
                        SELECT profile_id
                        FROM gata_project_extraction_profiles
                        WHERE project_id = :projectId
                        ORDER BY created, profile_id
                        """)
                .param("projectId", projectId)
                .query(UUID.class)
                .list();
        return new Settings(hold, candidates);
    }

    /**
     * Replaces the hold and the candidate list. Candidates are deleted and inserted again with one
     * timestamp, then ordered by id, so their order is stable but carries no meaning: ties between
     * candidates are settled by the resolver, not by list position.
     */
    public void save(UUID projectId, Settings settings) {
        saveHold(projectId, settings.holdAfterStep());
        jdbc.sql("DELETE FROM gata_project_extraction_profiles WHERE project_id = :projectId")
                .param("projectId", projectId)
                .update();
        for (UUID profileId : settings.candidateProfileIds()) {
            jdbc.sql("""
                            INSERT INTO gata_project_extraction_profiles (project_id, profile_id)
                            VALUES (:projectId, :profileId)
                            """)
                    .param("projectId", projectId)
                    .param("profileId", profileId)
                    .update();
        }
    }

    /** Sets the hold alone, leaving the candidates as they are. */
    public void saveHold(UUID projectId, @Nullable Step holdAfterStep) {
        jdbc.sql("""
                        INSERT INTO gata_project_ingestion_settings (project_id, hold_after_step)
                        VALUES (:projectId, :hold)
                        ON CONFLICT (project_id) DO UPDATE SET hold_after_step = EXCLUDED.hold_after_step
                        """)
                .param("projectId", projectId)
                .param("hold", holdAfterStep == null ? null : holdAfterStep.id())
                .update();
    }

    /** The project's language; {@link ProjectLanguage#DEFAULT} when it has no row or has chosen none. */
    public ProjectLanguage language(UUID projectId) {
        return jdbc.sql("""
                        SELECT language
                        FROM gata_project_ingestion_settings
                        WHERE project_id = :projectId AND language IS NOT NULL
                        """)
                .param("projectId", projectId)
                .query(String.class)
                .optional()
                .map(ProjectLanguage::parse)
                .orElse(ProjectLanguage.DEFAULT);
    }

    /**
     * Sets the language alone. Kept out of {@link Settings}, which {@link #save} writes as a whole:
     * a caller that replaces the candidates cannot reset the language by leaving it out.
     */
    public void saveLanguage(UUID projectId, ProjectLanguage language) {
        jdbc.sql("""
                        INSERT INTO gata_project_ingestion_settings (project_id, language)
                        VALUES (:projectId, :language)
                        ON CONFLICT (project_id) DO UPDATE SET language = EXCLUDED.language
                        """)
                .param("projectId", projectId)
                .param("language", language.code())
                .update();
    }

    /** The document, if it and its project and customer are not soft deleted. */
    public Optional<DocumentRef> findDocument(UUID documentId) {
        return jdbc.sql("""
                        SELECT d.id, d.project_id, p.customer_id, d.extraction_profile_id
                        FROM gata_documents d
                        JOIN gata_projects p ON p.id = d.project_id
                        JOIN gata_customers c ON c.id = p.customer_id
                        WHERE d.id = :documentId AND p.deleted_at IS NULL AND c.deleted_at IS NULL
                        """)
                .param("documentId", documentId)
                .query((rs, n) -> new DocumentRef(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                        rs.getObject("customer_id", UUID.class), rs.getObject("extraction_profile_id", UUID.class)))
                .optional();
    }

    /** Sets or, with null, removes the document's own profile. */
    public void setDocumentProfile(UUID documentId, @Nullable UUID profileId) {
        jdbc.sql("UPDATE gata_documents SET extraction_profile_id = :profileId WHERE id = :documentId")
                .param("documentId", documentId)
                .param("profileId", profileId)
                .update();
    }

    /** Counts of the latest run of each document's latest version. */
    public RunCounts counts(UUID projectId) {
        return jdbc.sql("""
                        SELECT count(*) FILTER (WHERE is_held)                                   AS held,
                               count(*) FILTER (WHERE step_status = 'FAILED')                    AS failed,
                               count(*) FILTER (WHERE completed_at IS NOT NULL)                  AS completed,
                               count(*) FILTER (WHERE NOT is_held AND step_status <> 'FAILED'
                                                  AND completed_at IS NULL)                      AS in_progress
                        FROM (
                            SELECT DISTINCT ON (document_id) is_held, step_status, completed_at
                            FROM v_gata_ingestion_details
                            WHERE project_id = :projectId
                            ORDER BY document_id, version_no DESC, run_no DESC
                        ) latest
                        """)
                .param("projectId", projectId)
                .query((rs, n) -> new RunCounts(rs.getInt("held"), rs.getInt("in_progress"), rs.getInt("failed"),
                        rs.getInt("completed")))
                .single();
    }
}
