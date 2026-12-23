package net.peaxy.gata.intake.ingestion;

import net.peaxy.gata.intake.extraction.language.ProjectLanguage;
import net.peaxy.gata.intake.ingestion.model.RunStepResult;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.Step;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/** The refresh columns of gata_ingestion_runs, and the documents a project refresh covers. */
@Repository
public class RunRefreshRepository {

    /**
     * The steps that build the document's structure from the run's extraction profile: table page
     * re-reading (310), table extraction (320) and chunking (400). The first of them in a run's step
     * list resolves the profile and records it on the run, and the others use the recorded one, so
     * the tables and the chunks of a run come from one structure.
     */
    public static final List<Step> STRUCTURE_STEPS = List.of(Step.REREAD_TABLE_PAGES, Step.EXTRACT_TABLES, Step.CHUNK);

    /** {@link #STRUCTURE_STEPS} as an SQL array of step ids. */
    private static final String STRUCTURE_STEP_IDS = STRUCTURE_STEPS.stream().map(s -> String.valueOf(s.id()))
            .collect(Collectors.joining(", ", "ARRAY[", "]"));

    /**
     * What a refresh request is checked against.
     *
     * @param runSteps     the step list the run has now, copied when it was created or last refreshed
     * @param currentSteps the step list a refresh gives it: the document type's list in
     *                     gata_map_ingestion_steps, or the run's own when the type has none any more
     */
    public record RunState(List<Step> runSteps, List<Step> currentSteps, String stepStatus) {

        public RunState {
            runSteps = List.copyOf(runSteps);
            currentSteps = List.copyOf(currentSteps);
        }

        /** Steps the pipeline gained since the run copied its list. */
        public List<Step> added() {
            return currentSteps.stream().filter(s -> !runSteps.contains(s)).toList();
        }

        /** Steps the pipeline dropped since the run copied its list. */
        public List<Step> removed() {
            return runSteps.stream().filter(s -> !currentSteps.contains(s)).toList();
        }
    }

    /**
     * A document of a project, with the completed run retrieval uses.
     *
     * @param activeRunId null when the document has no completed run yet
     * @param result      the active run's result for the step the refresh starts from; null when
     *                    there is no active run or the step has no result (not in its step list)
     */
    public record ProjectDocument(UUID documentId, String filename, @Nullable UUID activeRunId,
                                  RunStepResult.@Nullable Status result) {
    }

    /**
     * The document type's current step list and optional steps for a run, or the run's own when the
     * type has none. Shared by {@link #state} and {@link #request}, so the list checked is the list
     * written. Both come from the same row, so the optional steps are always a subset of the list.
     */
    private static final String CURRENT_STEPS = """
            SELECT r.id, r.steps AS run_steps, coalesce(m.steps, r.steps) AS current_steps,
                   CASE WHEN m.ext IS NULL THEN r.optional_steps ELSE m.optional_steps END AS current_optional,
                   r.step_status, r.step_status, s.language AS project_language
            FROM gata_ingestion_runs r
            JOIN gata_document_versions v ON v.id = r.version_id
            JOIN gata_documents d ON d.id = v.document_id
            LEFT JOIN gata_map_ingestion_steps m ON m.ext = d.file_ext
            LEFT JOIN gata_project_ingestion_settings s ON s.project_id = d.project_id
            WHERE r.id = :runId""";

    private final JdbcClient jdbc;

    public RunRefreshRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The step a run must be refreshed from for its extraction profile to be resolved again: the
     * first of {@link #STRUCTURE_STEPS} in its step list. Null when the list has none of them.
     */
    public static @Nullable Step profileStep(List<Step> steps) {
        return steps.stream().filter(STRUCTURE_STEPS::contains).min(Step::compareTo).orElse(null);
    }

    /** The run's refresh, or {@link Refresh#NONE} when it was never refreshed or does not exist. */
    public Refresh forRun(UUID runId) {
        return jdbc.sql("SELECT refresh_mode, refresh_requested_at FROM gata_ingestion_runs WHERE id = :runId")
                .param("runId", runId)
                .query((rs, n) -> {
                    String mode = rs.getString("refresh_mode");
                    Timestamp at = rs.getTimestamp("refresh_requested_at");
                    // The CHECK sets both or neither, and holds only Mode codes, which are the constant names.
                    return mode == null || at == null ? Refresh.NONE
                            : new Refresh(Refresh.Mode.valueOf(mode), at.toInstant());
                })
                .optional()
                .orElse(Refresh.NONE);
    }

    public Optional<RunState> state(UUID runId) {
        return jdbc.sql(CURRENT_STEPS)
                .param("runId", runId)
                .query((rs, n) -> new RunState(steps(rs.getArray("run_steps")), steps(rs.getArray("current_steps")),
                        rs.getString("step_status")))
                .optional();
    }

    /**
     * Puts the run back to {@code fromStep} as PENDING with the refresh recorded, so the worker
     * claims it and runs that step and every later one again. The run takes the document type's
     * current step list and optional steps, so a step added to the pipeline after the run was
     * created (such as table re-extraction) runs too, a step removed from it, whose handler may be
     * gone, does not, and a step made optional or required since behaves as it now should.
     * Only a run that is not being worked on (DONE, including completed, or FAILED) is changed;
     * the condition is in the statement, so a worker claiming the run at the same moment cannot
     * be overwritten. The step results of {@code fromStep} and every later step are deleted in
     * the same statement: those steps run again and write new ones. A run between two steps of a
     * lane gives up its slot: it goes back through admission when it reaches a lane step again, so
     * a run refreshed back to parsing does not keep the model steps' lane full while it parses.
     *
     * <p><b>Extraction profile.</b> The run's recorded profile is cleared when no step of
     * {@link #STRUCTURE_STEPS} in the new step list comes before {@code fromStep}: every step that
     * builds the structure then runs again, and the first resolves the profile anew, so a project
     * that changed its candidates gets them. A refresh from a later step keeps the recorded profile,
     * because the steps before it built their tables or chunks with that profile, and a different
     * one would give the rest of the run another structure.
     *
     * @return false when the run was not in a state to refresh, or {@code fromStep} is not in the
     *         current step list
     */
    public boolean request(UUID runId, Step fromStep, Refresh.Mode mode) {
        return jdbc.sql("WITH pipeline AS (" + CURRENT_STEPS + ")\n" + """
                        , run AS (
                            UPDATE gata_ingestion_runs r
                            SET steps = c.current_steps, optional_steps = c.current_optional, current_step = :fromStep,
                                step_status = 'PENDING', attempts = 0,
                                next_attempt_at = now(), completed_at = NULL, error = NULL, locked_by = NULL,
                                lease_expires_at = NULL, refresh_mode = :mode, refresh_requested_at = now(),
                                lane = NULL, lane_entered_at = NULL,
                                language = CASE WHEN :fromStep <= :chunkStep
                                                THEN coalesce(c.project_language, :defaultLanguage)
                                                ELSE r.language END,
                                extraction_profile_id = CASE
                                    WHEN EXISTS (SELECT 1 FROM unnest(c.current_steps) AS s(step)
                                                 WHERE s.step = ANY (%s) AND s.step < :fromStep)
                                        THEN r.extraction_profile_id
                                    ELSE NULL
                                END
                            FROM pipeline c
                            WHERE r.id = c.id
                              AND r.step_status IN ('DONE', 'FAILED')
                              AND :fromStep = ANY (c.current_steps)
                            RETURNING r.id
                        ), cleared AS (
                            DELETE FROM gata_run_step_results s
                            USING run
                            WHERE s.ingestion_run_id = run.id AND s.step >= :fromStep
                        )
                        SELECT count(*) FROM run
                        """.formatted(STRUCTURE_STEP_IDS))
                .param("runId", runId)
                .param("fromStep", fromStep.id())
                .param("mode", mode.code())
                .param("chunkStep", Step.CHUNK.id())
                .param("defaultLanguage", ProjectLanguage.DEFAULT.code())
                .query(Long.class)
                .single() == 1;
    }

    /**
     * The project's documents with their active runs, by file name, and each active run's result
     * for {@code step}, so a refresh that fills gaps can pick the runs without a query per document.
     */
    public List<ProjectDocument> projectDocuments(UUID projectId, Step step) {
        return jdbc.sql("""
                        SELECT d.id, d.original_filename, d.active_run_id, res.status
                        FROM gata_documents d
                        LEFT JOIN gata_run_step_results res
                               ON res.ingestion_run_id = d.active_run_id AND res.step = :step
                        WHERE d.project_id = :projectId
                        ORDER BY lower(d.original_filename)
                        """)
                .param("projectId", projectId)
                .param("step", step.id())
                .query((rs, n) -> {
                    String status = rs.getString("status");
                    return new ProjectDocument(rs.getObject("id", UUID.class), rs.getString("original_filename"),
                            rs.getObject("active_run_id", UUID.class),
                            status == null ? null : RunStepResult.Status.valueOf(status));
                })
                .list();
    }

    /** A step list as the run stores it; ids outside the enum stop at startup ({@code StepCatalogVerifier}). */
    private static List<Step> steps(Array array) throws SQLException {
        return Arrays.stream((Integer[]) array.getArray()).map(Step::of).toList();
    }
}
