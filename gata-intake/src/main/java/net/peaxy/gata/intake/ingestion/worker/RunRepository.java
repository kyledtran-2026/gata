package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.ingestion.model.RunStepResult;
import net.peaxy.gata.intake.ingestion.step.ItemCounts;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.Steps;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.sql.Types;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/**
 * Run state changes for the worker (Phase 1 design, section 6). Every update after the claim is
 * guarded by {@code locked_by = :workerId AND step_status = 'RUNNING'}, so a worker that has lost
 * its lease cannot overwrite the new owner's state; those methods return false in that case.
 */
@Repository
public class RunRepository {

    private final JdbcClient jdbc;

    public RunRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Claims up to {@code limit} runs and moves DONE runs to their next step, in one statement.
     * SKIP LOCKED keeps instances from claiming the same run. Runs whose next step is in
     * {@code fullSteps} are left for later, because this instance has no free slot for them.
     *
     * <p>A DONE run whose next step comes after its {@code hold_after_step} is not claimed: it waits,
     * finished up to its hold point, until it is released (hold_after_step set to NULL).
     */
    public List<ClaimedRun> claim(int limit, String workerId, Duration lease, Collection<Integer> fullSteps) {
        String full = fullSteps.stream().map(String::valueOf).collect(Collectors.joining(",", "{", "}"));
        return jdbc.sql("""
                        WITH candidates AS (
                            SELECT id
                            FROM gata_ingestion_runs
                            WHERE ((step_status = 'DONE' AND current_step <> gata_last_step()
                                    AND (hold_after_step IS NULL
                                         OR steps[array_position(steps, current_step) + 1] <= hold_after_step))
                                OR (step_status = 'PENDING' AND next_attempt_at <= now())
                                OR (step_status = 'RUNNING' AND lease_expires_at < now()))
                              AND (CASE WHEN step_status = 'DONE'
                                        THEN steps[array_position(steps, current_step) + 1]
                                        ELSE current_step END) <> ALL (CAST(:fullSteps AS integer[]))
                            ORDER BY next_attempt_at
                            LIMIT :limit
                            FOR UPDATE SKIP LOCKED
                        )
                        UPDATE gata_ingestion_runs r
                        SET current_step     = CASE WHEN r.step_status = 'DONE'
                                                    THEN r.steps[array_position(r.steps, r.current_step) + 1]
                                                    ELSE r.current_step END,
                            attempts         = CASE WHEN r.step_status = 'DONE' THEN 1 ELSE r.attempts + 1 END,
                            step_status      = 'RUNNING',
                            locked_by        = :workerId,
                            lease_expires_at = now() + make_interval(secs => :leaseSeconds),
                            error            = NULL
                        FROM candidates c
                        WHERE r.id = c.id
                        RETURNING r.id, r.current_step, r.attempts, r.current_step = ANY (r.optional_steps) AS optional
                        """)
                .param("fullSteps", full)
                .param("limit", limit)
                .param("workerId", workerId)
                .param("leaseSeconds", lease.toSeconds())
                .query((rs, n) -> new ClaimedRun(rs.getObject("id", UUID.class), rs.getInt("current_step"), rs.getInt("attempts"),
                        rs.getBoolean("optional")))
                .list();
    }

    /** Gives a claimed run back without counting the attempt (no free slot for its step). */
    public boolean release(UUID runId, String workerId) {
        return guarded("""
                UPDATE gata_ingestion_runs
                SET step_status = 'PENDING', attempts = greatest(attempts - 1, 0), locked_by = NULL,
                    lease_expires_at = NULL, next_attempt_at = now()
                WHERE id = :runId AND locked_by = :workerId AND step_status = 'RUNNING'
                """, runId, workerId);
    }

    /** Extends the lease. False means another worker owns the run now. */
    public boolean heartbeat(UUID runId, String workerId, Duration lease) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET lease_expires_at = now() + make_interval(secs => :leaseSeconds)
                        WHERE id = :runId AND locked_by = :workerId AND step_status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param("workerId", workerId)
                .param("leaseSeconds", lease.toSeconds())
                .update() == 1;
    }

    /**
     * Marks the current step DONE. At the last step this also sets completed_at and makes the run the
     * document's active run, unless the document already points to a run of a newer version.
     */
    @Transactional
    public boolean markDone(UUID runId, String workerId) {
        Optional<Integer> step = jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET step_status = 'DONE', attempts = 0, locked_by = NULL, lease_expires_at = NULL,
                            completed_at = CASE WHEN current_step = gata_last_step() THEN now() END
                        WHERE id = :runId AND locked_by = :workerId AND step_status = 'RUNNING'
                        RETURNING current_step
                        """)
                .param("runId", runId)
                .param("workerId", workerId)
                .query(Integer.class)
                .optional();
        if (step.isEmpty()) {
            return false;
        }
        if (step.get() == Steps.COMPLETED) {
            jdbc.sql("""
                            UPDATE gata_documents d
                            SET active_run_id = r.id
                            FROM gata_ingestion_runs r
                            JOIN gata_document_versions v ON v.id = r.version_id
                            WHERE r.id = :runId
                              AND d.id = v.document_id
                              AND NOT EXISTS (
                                  SELECT 1
                                  FROM gata_ingestion_runs ar
                                  JOIN gata_document_versions av ON av.id = ar.version_id
                                  WHERE ar.id = d.active_run_id AND av.version_no > v.version_no)
                            """)
                    .param("runId", runId)
                    .update();
        }
        return true;
    }

    /** Puts the step back to PENDING; it is claimed again after {@code delay}. */
    public boolean markRetry(UUID runId, String workerId, String error, Duration delay) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET step_status = 'PENDING', locked_by = NULL, lease_expires_at = NULL, error = :error,
                            next_attempt_at = now() + make_interval(secs => :delaySeconds)
                        WHERE id = :runId AND locked_by = :workerId AND step_status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param("workerId", workerId)
                .param("error", error)
                .param("delaySeconds", delay.toSeconds())
                .update() == 1;
    }

    public boolean markFailed(UUID runId, String workerId, String error) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET step_status = 'FAILED', locked_by = NULL, lease_expires_at = NULL, error = :error
                        WHERE id = :runId AND locked_by = :workerId AND step_status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param("workerId", workerId)
                .param("error", error)
                .update() == 1;
    }

    public boolean setMineruTask(UUID runId, String workerId, String taskId, URI baseUrl) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET mineru_task_id = :taskId, mineru_instance = :baseUrl
                        WHERE id = :runId AND locked_by = :workerId AND step_status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param("workerId", workerId)
                .param("taskId", taskId)
                .param("baseUrl", baseUrl.toString())
                .update() == 1;
    }

    public boolean clearMineruTask(UUID runId, String workerId) {
        return guarded("""
                UPDATE gata_ingestion_runs
                SET mineru_task_id = NULL, mineru_instance = NULL
                WHERE id = :runId AND locked_by = :workerId AND step_status = 'RUNNING'
                """, runId, workerId);
    }

    /** Records the extraction profile version step 400 uses, so the run can be explained and repeated later. */
    public boolean setExtractionProfile(UUID runId, String workerId, UUID profileId) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET extraction_profile_id = :profileId
                        WHERE id = :runId AND locked_by = :workerId AND step_status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param("workerId", workerId)
                .param("profileId", profileId)
                .update() == 1;
    }

    /** Everything a step needs, read after the claim. */
    public Optional<RunContext> loadContext(UUID runId, String workerId, BooleanSupplier leaseHeld) {
        return jdbc.sql("""
                        SELECT r.id, r.current_step, r.attempts, r.object_prefix, r.mineru_task_id, r.mineru_instance,
                               v.version_no, v.source_key, v.size_bytes, v.content_type,
                               d.id AS document_id, d.object_name, d.original_filename, d.file_ext
                        FROM gata_ingestion_runs r
                        JOIN gata_document_versions v ON v.id = r.version_id
                        JOIN gata_documents d ON d.id = v.document_id
                        WHERE r.id = :runId
                        """)
                .param("runId", runId)
                .query((rs, n) -> new RunContext(
                        rs.getObject("id", UUID.class), workerId, rs.getInt("current_step"), rs.getInt("attempts"),
                        rs.getString("object_prefix"), rs.getObject("document_id", UUID.class), rs.getString("object_name"),
                        rs.getString("original_filename"), rs.getString("file_ext"), rs.getInt("version_no"),
                        rs.getString("source_key"), rs.getLong("size_bytes"), rs.getString("content_type"),
                        rs.getString("mineru_task_id"),
                        rs.getString("mineru_instance") == null ? null : URI.create(rs.getString("mineru_instance")),
                        leaseHeld))
                .optional();
    }

    // ---------------------------------------------------------------- closing a step

    /**
     * Carries out a {@link StepDecision} in one transaction: closes the attempt, updates the run,
     * and writes the step's result row. The run update is guarded by the lease, so when another
     * worker owns the run now nothing is written but the attempt's close, and the method returns
     * false. Writing the result in the same transaction as the run means a run never moves on
     * without its step's result, and a result never says DONE for a run that did not move on.
     *
     * @param detailsJson the attempt's details as JSON object text, also the result's details
     * @param retryDelay  the backoff when the decision is a retry
     */
    @Transactional
    public boolean close(ClaimedRun claimed, String workerId, UUID logId, StepDecision decision, String detailsJson,
                         Duration retryDelay) {
        finishAttempt(logId, decision.attempt(), decision.attemptError(), detailsJson);
        boolean owned = switch (decision.run()) {
            case DONE -> markDone(claimed.runId(), workerId);
            case RETRY -> markRetry(claimed.runId(), workerId, requireError(decision), retryDelay);
            case FAILED -> markFailed(claimed.runId(), workerId, requireError(decision));
        };
        if (owned && decision.row() != null) {
            saveResult(claimed.runId(), claimed.step(), logId, decision.row(), detailsJson);
        }
        return owned;
    }

    /**
     * Fails a run whose worker kept dying mid-step (each expired lease counts as an attempt), with
     * a FAILED result for the step. No attempt of this worker closed it, so the result has no
     * attempt id.
     */
    @Transactional
    public boolean failExhausted(ClaimedRun claimed, String workerId, String error) {
        if (!markFailed(claimed.runId(), workerId, error)) {
            return false;
        }
        saveResult(claimed.runId(), claimed.step(), null,
                new StepDecision.Row(RunStepResult.Status.FAILED, null, error), "{}");
        return true;
    }

    /** Writes or replaces the step's gata_run_step_results row. */
    void saveResult(UUID runId, int step, @Nullable UUID logId, StepDecision.Row row, String detailsJson) {
        ItemCounts items = row.items();
        jdbc.sql("""
                        INSERT INTO gata_run_step_results (ingestion_run_id, step, status, attempt_id,
                                                           items_total, items_ok, items_failed, items_skipped,
                                                           error, details, updated)
                        VALUES (:runId, :step, :status, :logId, :total, :ok, :failed, :skipped,
                                :error, CAST(:details AS jsonb), now())
                        ON CONFLICT (ingestion_run_id, step) DO UPDATE
                        SET status = EXCLUDED.status, attempt_id = EXCLUDED.attempt_id,
                            items_total = EXCLUDED.items_total, items_ok = EXCLUDED.items_ok,
                            items_failed = EXCLUDED.items_failed, items_skipped = EXCLUDED.items_skipped,
                            error = EXCLUDED.error, details = EXCLUDED.details, updated = now()
                        """)
                .param("runId", runId)
                .param("step", step)
                .param("status", row.status().name())
                .param("logId", logId, Types.OTHER)
                .param("total", items == null ? null : items.total(), Types.INTEGER)
                .param("ok", items == null ? null : items.ok(), Types.INTEGER)
                .param("failed", items == null ? null : items.failed(), Types.INTEGER)
                .param("skipped", items == null ? null : items.skipped(), Types.INTEGER)
                .param("error", row.error(), Types.VARCHAR)
                .param("details", detailsJson)
                .update();
    }

    private static String requireError(StepDecision decision) {
        if (decision.runError() == null) {
            throw new IllegalStateException("A " + decision.run() + " decision needs an error");
        }
        return decision.runError();
    }

    // ---------------------------------------------------------------- step log

    /** Closes attempts left RUNNING by a worker that stopped; called before a run is resumed. */
    public void failStaleAttempts(UUID runId) {
        jdbc.sql("""
                        UPDATE gata_ingestion_step_log
                        SET status = 'FAILED', outcome = 'LEASE_LOST', finished_at = now(), error = 'lease expired'
                        WHERE run_id = :runId AND status = 'RUNNING'
                        """)
                .param("runId", runId)
                .update();
    }

    public UUID startAttempt(UUID runId, int step, int attempt, String workerId) {
        return jdbc.sql("""
                        INSERT INTO gata_ingestion_step_log (run_id, step, attempt, status, worker_id)
                        VALUES (:runId, :step, :attempt, 'RUNNING', :workerId)
                        RETURNING id
                        """)
                .param("runId", runId)
                .param("step", step)
                .param("attempt", attempt)
                .param("workerId", workerId)
                .query(UUID.class)
                .single();
    }

    /**
     * Closes an attempt. The log status follows from the outcome ({@link AttemptOutcome#status()}).
     *
     * @param detailsJson JSON object text
     */
    public void finishAttempt(UUID logId, AttemptOutcome outcome, @Nullable String error, String detailsJson) {
        jdbc.sql("""
                        UPDATE gata_ingestion_step_log
                        SET status = :status, outcome = :outcome, finished_at = now(), error = :error,
                            details = CAST(:details AS jsonb)
                        WHERE id = :logId
                        """)
                .param("logId", logId)
                .param("status", outcome.status())
                .param("outcome", outcome.name())
                .param("error", error)
                .param("details", detailsJson)
                .update();
    }

    /**
     * Time from the start of attempt 1 of the step to now. The database clock is used for both ends,
     * so clock skew between GATA and Postgres can't distort it. A retriggered step starts a new
     * attempt 1, and the latest one counts.
     */
    public Optional<Duration> timeSinceFirstAttempt(UUID runId, int step) {
        return jdbc.sql("""
                    SELECT extract(epoch FROM now() - started_at)
                    FROM gata_ingestion_step_log
                    WHERE run_id = :runId AND step = :step AND attempt = 1
                    ORDER BY started_at DESC
                    LIMIT 1
                    """)
                .param("runId", runId)
                .param("step", step)
                .query(Double.class)
                .optional()
                .map(seconds -> Duration.ofMillis(Math.round(seconds * 1000)));
    }

    /** Step ids used in any step list, for the startup check that each has a handler. */
    public Set<Integer> mappedStepIds() {
        return Set.copyOf(jdbc.sql("SELECT DISTINCT unnest(steps) FROM gata_map_ingestion_steps")
                .query(Integer.class)
                .list());
    }

    private boolean guarded(String sql, UUID runId, String workerId) {
        return jdbc.sql(sql).param("runId", runId).param("workerId", workerId).update() == 1;
    }
}
