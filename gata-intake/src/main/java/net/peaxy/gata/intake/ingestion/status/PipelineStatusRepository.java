package net.peaxy.gata.intake.ingestion.status;

import net.peaxy.gata.intake.ingestion.model.RunStepResult;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.ActiveAttempt;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.Attempt;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.Run;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.RunFilter;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.State;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.StateCount;
import net.peaxy.gata.intake.ingestion.status.PipelineStatus.StepTime;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-only queries for the pipeline status endpoints. Everything comes from the existing views
 * (gata_run_status, gata_run_step_times, gata_step_progress) and gata_ingestion_step_log, so the
 * API and psql always show the same states; nothing here derives a state of its own.
 *
 * <p>Intervals are turned into whole seconds in SQL ({@code extract(epoch ...)::bigint}) because
 * the JDBC driver returns them as PGInterval, which does not map to a Java type cleanly.
 *
 * <p>A customer filter goes through gata_projects rather than a column of the view, so the views
 * stay as they are.
 */
@Repository
public class PipelineStatusRepository {

    private static final String RUN_COLUMNS = """
            s.run_id, s.project_id, s.project, s.document_id, s.document, s.version_no, s.run_no, s.state,
            s.step, s.step_code, s.step_status, s.step_position, s.step_count, s.next_step, s.attempts,
            s.items_total, s.items_done, s.items_failed, s.percent,
            extract(epoch FROM s.step_elapsed)::bigint    AS step_elapsed_s,
            extract(epoch FROM s.step_remaining)::bigint  AS step_remaining_s,
            s.last_item,
            extract(epoch FROM s.since_last_item)::bigint AS since_last_item_s,
            extract(epoch FROM s.run_elapsed)::bigint     AS run_elapsed_s,
            extract(epoch FROM s.run_waiting)::bigint     AS run_waiting_s,
            s.hold_after_step, s.refresh_mode,
            extract(epoch FROM s.retry_in)::bigint        AS retry_in_s,
            s.error, s.created, s.completed_at, s.gap_steps""";

    /** The newest run of the row's document, for {@link RunFilter#latest()}. */
    private static final String LATEST = """
            s.run_id = (SELECT r2.id
                        FROM gata_ingestion_runs r2
                        JOIN gata_document_versions v2 ON v2.id = r2.version_id
                        WHERE v2.document_id = s.document_id
                        ORDER BY r2.created DESC
                        LIMIT 1)""";

    /** Runs of the customer's projects; an indexed subquery on gata_projects.customer_id. */
    private static final String OF_CUSTOMER =
            "s.project_id IN (SELECT cp.id FROM gata_projects cp WHERE cp.customer_id = :customerId)";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public PipelineStatusRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * The run's row of gata_run_status. LIMIT 1 because the view joins the running attempt's
     * progress, and for a moment after a lease is lost the old attempt's log row is still RUNNING
     * next to the new one; the worker marks it FAILED before starting the new attempt.
     */
    public Optional<Run> run(UUID runId) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + "\nFROM gata_run_status s\nWHERE s.run_id = :runId\nLIMIT 1")
                .param("runId", runId)
                .query(PipelineStatusRepository::mapRun)
                .optional();
    }

    /** Rows of gata_run_status matching the filter, newest first. */
    public List<Run> runs(RunFilter filter) {
        Map<String, Object> params = new HashMap<>();
        String sql = "SELECT " + RUN_COLUMNS + "\nFROM gata_run_status s\n" + where(filter, params)
                + "\nORDER BY s.created DESC, s.run_id DESC\nLIMIT :limit";
        params.put("limit", filter.limit());
        return jdbc.sql(sql).params(params).query(PipelineStatusRepository::mapRun).list();
    }

    /**
     * Every step of the run's step list in order, with its timing where it has attempts. The list
     * comes from the run's own steps array, so steps not reached yet are included and a UI can
     * draw the whole pipeline; steps a refresh dropped from the list are not.
     */
    public List<StepTime> stepTimes(UUID runId, int currentPosition, String currentStepStatus) {
        return jdbc.sql("SELECT u.position, u.step, s.code AS step_code,\n" + RunStepResult.COLUMNS + ",\n" + """
                               coalesce(t.attempts, 0)        AS attempts,
                               coalesce(t.failed_attempts, 0) AS failed_attempts,
                               coalesce(t.running, false)     AS running,
                               extract(epoch FROM date_trunc('second', t.total_time))::bigint AS total_s,
                               extract(epoch FROM date_trunc('second', t.done_time))::bigint  AS done_s,
                               t.first_started, t.last_finished
                        FROM gata_ingestion_runs r
                        CROSS JOIN LATERAL unnest(r.steps) WITH ORDINALITY AS u(step, position)
                        JOIN gata_ingestion_steps s ON s.id = u.step
                        LEFT JOIN gata_run_step_times t ON t.run_id = r.id AND t.step = u.step
                        LEFT JOIN gata_run_step_results res ON res.ingestion_run_id = r.id AND res.step = u.step
                        LEFT JOIN gata_ingestion_steps st ON st.id = res.step
                        WHERE r.id = :runId
                        ORDER BY u.position
                        """)
                .param("runId", runId)
                .query((rs, n) -> {
                    int position = rs.getInt("position");
                    return new StepTime(position, rs.getInt("step"), rs.getString("step_code"),
                            StepTime.phase(position, currentPosition, currentStepStatus), rs.getInt("attempts"),
                            rs.getInt("failed_attempts"), rs.getBoolean("running"), nullableLong(rs, "total_s"),
                            nullableLong(rs, "done_s"), instant(rs, "first_started"), instant(rs, "last_finished"),
                            RunStepResult.read(rs));
                })
                .list();
    }

    /** Every attempt of the run, oldest first, with the step-specific details each one stored. */
    public List<Attempt> attempts(UUID runId) {
        return jdbc.sql("""
                        SELECT l.id, l.step, s.code AS step_code, l.attempt, l.status, l.worker_id,
                               l.started_at, l.finished_at,
                               extract(epoch FROM coalesce(l.finished_at, now()) - l.started_at)::bigint AS duration_s,
                               l.error, l.progress_total, l.progress_done, l.progress_failed,
                               l.progress_last_item, l.details::text AS details
                        FROM gata_ingestion_step_log l
                        JOIN gata_ingestion_steps s ON s.id = l.step
                        WHERE l.run_id = :runId
                        ORDER BY l.started_at, l.id
                        """)
                .param("runId", runId)
                .query((rs, n) -> new Attempt(rs.getObject("id", UUID.class), rs.getInt("step"),
                        rs.getString("step_code"), rs.getInt("attempt"), rs.getString("status"),
                        rs.getString("worker_id"), instant(rs, "started_at"), instant(rs, "finished_at"),
                        rs.getLong("duration_s"), rs.getString("error"), nullableInt(rs, "progress_total"),
                        rs.getInt("progress_done"), rs.getInt("progress_failed"), rs.getString("progress_last_item"),
                        json.readTree(rs.getString("details"))))
                .list();
    }

    /**
     * Runs a worker holds now, longest running first. Taken from gata_ingestion_runs, where the
     * lease lives, with the newest running attempt's progress joined in: a run whose worker died
     * still shows here, with a negative lease, until another instance claims it.
     *
     * @param customerId only runs of this customer's projects; null for every customer
     * @param projectId  only runs of this project; null for every project
     */
    public List<ActiveAttempt> active(@Nullable UUID customerId, @Nullable UUID projectId) {
        Map<String, Object> params = new HashMap<>();
        StringBuilder filters = new StringBuilder();
        if (customerId != null) {
            filters.append("\n  AND p.customer_id = :customerId");
            params.put("customerId", customerId);
        }
        if (projectId != null) {
            filters.append("\n  AND d.project_id = :projectId");
            params.put("projectId", projectId);
        }
        return jdbc.sql("""
                        SELECT r.id AS run_id, p.id AS project_id, p.name AS project, d.original_filename AS document,
                               r.current_step AS step, s.code AS step_code,
                               coalesce(sp.attempt, r.attempts) AS attempt, r.locked_by,
                               coalesce(sp.started_at, r.updated) AS started_at,
                               extract(epoch FROM now() - coalesce(sp.started_at, r.updated))::bigint AS elapsed_s,
                               sp.progress_total, sp.progress_done, sp.progress_failed, sp.percent,
                               extract(epoch FROM sp.remaining)::bigint       AS remaining_s,
                               sp.progress_last_item,
                               extract(epoch FROM sp.since_last_item)::bigint AS since_last_item_s,
                               extract(epoch FROM r.lease_expires_at - now())::bigint AS lease_s
                        FROM gata_ingestion_runs r
                        JOIN gata_document_versions v ON v.id = r.version_id
                        JOIN gata_documents d ON d.id = v.document_id
                        JOIN gata_projects p ON p.id = d.project_id
                        JOIN gata_ingestion_steps s ON s.id = r.current_step
                        LEFT JOIN LATERAL (SELECT *
                                           FROM gata_step_progress x
                                           WHERE x.run_id = r.id AND x.step = r.current_step
                                           ORDER BY x.attempt DESC
                                           LIMIT 1) sp ON true
                        WHERE r.step_status = 'RUNNING'""" + filters + """

                        ORDER BY started_at
                        """)
                .params(params)
                .query((rs, n) -> {
                    long lease = rs.getLong("lease_s");
                    return new ActiveAttempt(rs.getObject("run_id", UUID.class), rs.getObject("project_id", UUID.class),
                            rs.getString("project"), rs.getString("document"), rs.getInt("step"),
                            rs.getString("step_code"), rs.getInt("attempt"), rs.getString("locked_by"),
                            instant(rs, "started_at"), rs.getLong("elapsed_s"), nullableInt(rs, "progress_total"),
                            nullableInt(rs, "progress_done"), nullableInt(rs, "progress_failed"),
                            rs.getObject("percent", BigDecimal.class), nullableLong(rs, "remaining_s"),
                            rs.getString("progress_last_item"), nullableLong(rs, "since_last_item_s"), lease, lease < 0);
                })
                .list();
    }

    /**
     * Runs grouped by step and state. A QUEUED run is grouped under the step it waits to start:
     * in gata_run_status its {@code step} is the step it finished and {@code next_step} the one a
     * worker will claim it for.
     */
    public List<StateCount> stateCounts(RunFilter scope) {
        Map<String, Object> params = new HashMap<>();
        String sql = """
                SELECT CASE WHEN s.state = 'QUEUED' THEN coalesce(s.next_step, s.step) ELSE s.step END AS queue_step,
                       s.state, count(*) AS runs
                FROM gata_run_status s
                """ + where(scope, params) + """

                GROUP BY 1, 2
                """;
        String grouped = "SELECT g.queue_step, st.code AS step_code, g.state, g.runs\nFROM (" + sql
                + ") g\nJOIN gata_ingestion_steps st ON st.id = g.queue_step\nORDER BY g.queue_step";
        return jdbc.sql(grouped)
                .params(params)
                .query((rs, n) -> new StateCount(rs.getInt("queue_step"), rs.getString("step_code"),
                        State.valueOf(rs.getString("state")), rs.getInt("runs")))
                .list();
    }

    // ---------------------------------------------------------------- helpers

    private static String where(RunFilter filter, Map<String, Object> params) {
        List<String> conditions = new ArrayList<>();
        if (!filter.states().isEmpty()) {
            // A collection parameter is expanded by Spring into IN (?, ?, ...).
            conditions.add("s.state IN (:states)");
            params.put("states", filter.states().stream().map(Enum::name).toList());
        }
        if (filter.customerId() != null) {
            conditions.add(OF_CUSTOMER);
            params.put("customerId", filter.customerId());
        }
        if (filter.projectId() != null) {
            conditions.add("s.project_id = :projectId");
            params.put("projectId", filter.projectId());
        }
        if (filter.documentId() != null) {
            conditions.add("s.document_id = :documentId");
            params.put("documentId", filter.documentId());
        }
        if (filter.open()) {
            conditions.add("s.state NOT IN ('COMPLETED', 'COMPLETED_WITH_GAPS')");
        }
        if (filter.latest()) {
            conditions.add(LATEST);
        }
        if (filter.before() != null) {
            // The PostgreSQL driver binds OffsetDateTime as timestamptz; it does not accept Instant.
            conditions.add("s.created < :before");
            params.put("before", filter.before().atOffset(ZoneOffset.UTC));
        }
        return conditions.isEmpty() ? "" : "WHERE " + String.join("\n  AND ", conditions);
    }

    private static Run mapRun(ResultSet rs, int rowNum) throws SQLException {
        return new Run(rs.getObject("run_id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getString("project"), rs.getObject("document_id", UUID.class), rs.getString("document"),
                rs.getInt("version_no"), rs.getInt("run_no"), State.valueOf(rs.getString("state")),
                rs.getInt("step"), rs.getString("step_code"), rs.getString("step_status"),
                rs.getInt("step_position"), rs.getInt("step_count"), nullableInt(rs, "next_step"),
                rs.getInt("attempts"), nullableInt(rs, "items_total"), nullableInt(rs, "items_done"),
                nullableInt(rs, "items_failed"), rs.getObject("percent", BigDecimal.class),
                nullableLong(rs, "step_elapsed_s"), nullableLong(rs, "step_remaining_s"), rs.getString("last_item"),
                nullableLong(rs, "since_last_item_s"), nullableLong(rs, "run_elapsed_s"),
                nullableLong(rs, "run_waiting_s"), nullableInt(rs, "hold_after_step"), rs.getString("refresh_mode"),
                nullableLong(rs, "retry_in_s"), rs.getString("error"), instant(rs, "created"),
                instant(rs, "completed_at"), List.of((Integer[]) rs.getArray("gap_steps").getArray()));
    }

    private static @Nullable Integer nullableInt(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, Integer.class);
    }

    private static @Nullable Long nullableLong(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, Long.class);
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
