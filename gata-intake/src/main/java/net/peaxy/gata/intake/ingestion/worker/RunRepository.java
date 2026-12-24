package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.ingestion.model.RunStepResult;
import net.peaxy.gata.intake.ingestion.step.ItemCounts;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.Step;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.sql.Types;
import java.time.Duration;
import java.util.Collection;
import java.util.EnumSet;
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
 *
 * <p><b>Lanes.</b> A run holds a slot of a {@link Lane} while {@code gata_ingestion_runs.lane} names
 * it. Only {@link #admit} sets it, under an advisory lock and only while the lane has a free slot;
 * {@link #claim} never moves a run into a lane step without it. The slot is given up when the run's
 * next step is outside the lane, when it stops at its hold point ({@link #markDone}), when it fails
 * ({@link #markFailed}), and when it is refreshed. A retry, a release, and an expired lease keep it:
 * the run is still in the lane.
 *
 * <p><b>Disabled projects.</b> Only runs of live projects ({@code v_gata_live_projects}) are claimed.
 * A step already running when its project is disabled finishes and is recorded; the run then stays
 * where it is, and is claimed for its next step once the project is enabled. {@link #admit} takes the
 * lane slot of such a run, so it does not keep other projects out of the lane.
 */
@Repository
public class RunRepository {

    /**
     * True when the run {@code r} belongs to a live project: neither it nor its customer is disabled
     * or deleted. An EXISTS rather than joins, so the claim's FOR UPDATE locks the run and nothing else.
     */
    static final String OF_LIVE_PROJECT = """
            EXISTS (SELECT 1
                    FROM gata_document_versions lv
                    JOIN gata_documents ld ON ld.id = lv.document_id
                    JOIN v_gata_live_projects lp ON lp.project_id = ld.project_id
                    WHERE lv.id = r.version_id)""";

    /**
     * The claim's candidate rows and the step each would run, for {@link #claim} and {@link #admit}.
     * {@code gata_claim_step} decides claimability; the first two conditions repeat the predicate of
     * gata_ingestion_runs_work_ix, so the index serves the scan. {@code %s} is the caller's filter.
     */
    private static final String CANDIDATES = """
            SELECT r.id, s.step
            FROM gata_ingestion_runs r
            CROSS JOIN LATERAL (SELECT gata_claim_step(r.steps, r.current_step, r.step_status, r.next_attempt_at,
                                                       r.lease_expires_at, r.hold_after_step) AS step) s
            WHERE r.step_status <> 'FAILED'
              AND NOT (r.step_status = 'DONE' AND r.current_step = gata_last_step())
              AND s.step IS NOT NULL
              AND s.step <> ALL (CAST(:blockedSteps AS integer[]))
              AND %s
              AND\s""" + OF_LIVE_PROJECT + """

            ORDER BY %s
            LIMIT :limit
            FOR UPDATE OF r SKIP LOCKED""";

    /**
     * Moves the candidates to their step as RUNNING under this worker's lease. A DONE run's attempt
     * count starts again at 1; any other run's grows by one, so an expired lease counts as an attempt.
     * {@code %s} sets the lane columns, or nothing.
     */
    private static final String TAKE = """
            UPDATE gata_ingestion_runs r
            SET current_step     = c.step,
                attempts         = CASE WHEN r.step_status = 'DONE' THEN 1 ELSE r.attempts + 1 END,
                step_status      = 'RUNNING',
                locked_by        = :workerId,
                lease_expires_at = now() + make_interval(secs => :leaseSeconds),
                error            = NULL%s
            FROM candidates c
            WHERE r.id = c.id
            RETURNING r.id, r.current_step, r.attempts, r.current_step = ANY (r.optional_steps) AS optional""";

    private final JdbcClient jdbc;
    private final Lanes lanes;

    @Autowired
    public RunRepository(JdbcClient jdbc, Lanes lanes) {
        this.jdbc = jdbc;
        this.lanes = lanes;
    }

    /** A repository without lanes, for code that builds one by hand (tests). */
    public RunRepository(JdbcClient jdbc) {
        this(jdbc, Lanes.NONE);
    }

    /**
     * Claims up to {@code limit} runs and moves DONE runs to their next step, in one statement.
     * SKIP LOCKED keeps instances from claiming the same run. Runs whose step is in
     * {@code blockedSteps} are left for later: this instance has no free slot for them.
     *
     * <p>A DONE run whose next step comes after its {@code hold_after_step} is not claimed: it waits,
     * finished up to its hold point, until it is released (hold_after_step set to NULL). A run whose
     * step is a lane step is claimed here only if it already holds a slot of that lane; otherwise it
     * waits for {@link #admit}.
     */
    public List<ClaimedRun> claim(int limit, String workerId, Duration lease, Collection<Step> blockedSteps) {
        return take(CANDIDATES.formatted(
                        "(r.lane IS NOT NULL OR s.step <> ALL (CAST(:laneSteps AS integer[])))", "r.next_attempt_at"),
                "", limit, workerId, lease, blockedSteps)
                .param("laneSteps", array(lanes.allSteps()))
                .query(RunRepository::claimed)
                .list();
    }

    /**
     * Lets runs into {@code lane} while it has free slots, and claims their first lane step, in one
     * transaction. The advisory lock makes the count and the claim one decision across instances:
     * without it, two instances could both see the last free slot and fill it twice.
     *
     * <p>Runs are let in by age ({@code created}), so documents go through the lane in upload order;
     * a retriggered or refreshed run, being older, goes before newer uploads. A run's first lane step
     * is the first one in its own step list, so a document type that skips a lane step enters at the
     * next one.
     *
     * @return the runs let in, already RUNNING at their step; empty when the lane is full
     */
    @Transactional
    public List<ClaimedRun> admit(Lane lane, int limit, String workerId, Duration lease,
                                  Collection<Step> blockedSteps) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", "gata.lane." + lane.name())
                .query((rs, n) -> 1)
                .single();
        freeSlotsOfPausedProjects(lane);
        int occupied = occupancy(lane);
        int free = Math.min(limit, lane.capacity() - occupied);
        if (free <= 0) {
            return List.of();
        }
        return take(CANDIDATES.formatted(
                        "r.lane IS NULL AND s.step = ANY (CAST(:laneSteps AS integer[]))", "r.created, r.id"),
                ",\n    lane = :lane,\n    lane_entered_at = now()", free, workerId, lease, blockedSteps)
                .param("laneSteps", array(lane.steps()))
                .param("lane", lane.name())
                .query(RunRepository::claimed)
                .list();
    }

    /**
     * Gives up the slots of runs whose project is no longer live, except of a run whose step is still
     * running. Without this a lane with one slot would wait for a disabled project. A run stops being
     * served in several ways (step done, retry, service pause, lost lease); doing it here, where the
     * slot is needed, covers them all. Enabled again, the run enters the lane by its age.
     */
    private void freeSlotsOfPausedProjects(Lane lane) {
        jdbc.sql("""
                        UPDATE gata_ingestion_runs r
                        SET lane = NULL, lane_entered_at = NULL
                        WHERE r.lane = :lane
                          AND (r.step_status <> 'RUNNING' OR r.lease_expires_at < now())
                          AND NOT\s""" + OF_LIVE_PROJECT)
                .param("lane", lane.name())
                .update();
    }

    /** Runs holding a slot of {@code lane} now. */
    public int occupancy(Lane lane) {
        return jdbc.sql("SELECT count(*) FROM gata_ingestion_runs WHERE lane = :lane")
                .param("lane", lane.name())
                .query(Integer.class)
                .single();
    }

    /**
     * Gives up the slots of lanes no longer configured, so a renamed or removed lane does not keep
     * runs out of its steps' new lane, or count against nothing. Called once at startup.
     *
     * @return runs whose slot was given up
     */
    public int clearUnknownLanes(Collection<String> configured) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET lane = NULL, lane_entered_at = NULL
                        WHERE lane IS NOT NULL AND lane <> ALL (CAST(:names AS text[]))
                        """)
                .param("names", configured.stream().map(n -> "\"" + n + "\"").collect(Collectors.joining(",", "{", "}")))
                .update();
    }

    private JdbcClient.StatementSpec take(String candidates, String laneSet, int limit, String workerId, Duration lease,
                                          Collection<Step> blockedSteps) {
        return jdbc.sql("WITH candidates AS (\n" + candidates + "\n)\n" + TAKE.formatted(laneSet))
                .param("blockedSteps", array(blockedSteps))
                .param("limit", limit)
                .param("workerId", workerId)
                .param("leaseSeconds", lease.toSeconds());
    }

    private static ClaimedRun claimed(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new ClaimedRun(rs.getObject("id", UUID.class), Step.of(rs.getInt("current_step")),
                rs.getInt("attempts"), rs.getBoolean("optional"));
    }

    /**
     * A Postgres array literal of the steps' ids, for {@code CAST(:x AS integer[])}: the database
     * stores steps by id.
     */
    static String array(Collection<Step> steps) {
        return steps.stream().map(Step::id).sorted().map(String::valueOf).collect(Collectors.joining(",", "{", "}"));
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
        leaveLaneUnlessNextStepIsIn(runId);
        if (Step.of(step.get()) == Step.last()) {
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

    /**
     * Gives up the run's lane slot unless its next step is in the same lane and the run is not
     * stopping at its hold point there. A run held inside a lane lets the next run in; its release
     * sends it back through {@link #admit}.
     */
    private void leaveLaneUnlessNextStepIsIn(UUID runId) {
        String lane = jdbc.sql("SELECT lane FROM gata_ingestion_runs WHERE id = :runId")
                .param("runId", runId)
                .query(String.class)
                .optional()
                .orElse(null);
        if (lane == null) {
            return;
        }
        Set<Step> laneSteps = lanes.find(lane).map(Lane::steps).orElse(Set.of());
        jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET lane = NULL, lane_entered_at = NULL
                        WHERE id = :runId
                          AND NOT coalesce(current_step <> gata_last_step()
                                           AND steps[array_position(steps, current_step) + 1]
                                               = ANY (CAST(:laneSteps AS integer[]))
                                           AND (hold_after_step IS NULL
                                                OR steps[array_position(steps, current_step) + 1] <= hold_after_step),
                                           false)
                        """)
                .param("runId", runId)
                .param("laneSteps", array(laneSteps))
                .update();
    }

    /** Puts the step back to PENDING; it is claimed again after {@code delay}. A lane slot is kept. */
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

    /**
     * Gives the run back after its step found a service down: PENDING again without counting the
     * attempt, claimable after {@code delay} (the service's next probe, or at once when the probe
     * finds it back). A lane slot is kept: the document still has the model steps to finish, and
     * another document entering the lane would wait for the same service.
     */
    public boolean markPaused(UUID runId, String workerId, String error, Duration delay) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET step_status = 'PENDING', attempts = greatest(attempts - 1, 0), locked_by = NULL,
                            lease_expires_at = NULL, error = :error,
                            next_attempt_at = now() + make_interval(secs => :delaySeconds)
                        WHERE id = :runId AND locked_by = :workerId AND step_status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param("workerId", workerId)
                .param("error", error)
                .param("delaySeconds", delay.toSeconds())
                .update() == 1;
    }

    /**
     * Times this run's step was paused ({@code PAUSED} attempts in the step log), for the limit on
     * pauses of one step: a server that answers probes but fails every request of one document
     * must not pause the run forever.
     */
    public int pauses(UUID runId, Step step) {
        return jdbc.sql("""
                        SELECT count(*) FROM gata_ingestion_step_log
                        WHERE run_id = :runId AND step = :step AND outcome = 'PAUSED'
                        """)
                .param("runId", runId)
                .param("step", step.id())
                .query(Integer.class)
                .single();
    }

    /** Stops the run as FAILED; it gives up its lane slot, so one bad document does not block the lane. */
    public boolean markFailed(UUID runId, String workerId, String error) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET step_status = 'FAILED', locked_by = NULL, lease_expires_at = NULL, error = :error,
                            lane = NULL, lane_entered_at = NULL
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

    /**
     * Records how well the run's extraction profile fits its document, as step 400 measured the
     * structure it chunked, so a project's fit is reported from its runs without building documents
     * again ({@code GET /projects/{projectId}/extraction-fit}).
     *
     * @param score     ProfileScore, 0 to 1
     * @param agreement OutlineAgreement.overall(), 0 to 1; null when the document has nothing to measure it against
     */
    public boolean setExtractionFit(UUID runId, String workerId, double score, @Nullable Double agreement) {
        return jdbc.sql("""
                        UPDATE gata_ingestion_runs
                        SET extraction_score = :score, extraction_agreement = :agreement
                        WHERE id = :runId AND locked_by = :workerId AND step_status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param("workerId", workerId)
                .param("score", score)
                .param("agreement", agreement, Types.DOUBLE)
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
                        rs.getObject("id", UUID.class), workerId, Step.of(rs.getInt("current_step")),
                        rs.getInt("attempts"), rs.getString("object_prefix"), rs.getObject("document_id", UUID.class),
                        rs.getString("object_name"),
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
     * @param retryDelay  the backoff when the decision is a retry; the wait for the service when it is a pause
     */
    @Transactional
    public boolean close(ClaimedRun claimed, String workerId, UUID logId, StepDecision decision, String detailsJson,
                         Duration retryDelay) {
        finishAttempt(logId, decision.attempt(), decision.attemptError(), detailsJson);
        boolean owned = switch (decision.run()) {
            case DONE -> markDone(claimed.runId(), workerId);
            case RETRY -> markRetry(claimed.runId(), workerId, requireError(decision), retryDelay);
            case FAILED -> markFailed(claimed.runId(), workerId, requireError(decision));
            case PAUSE -> markPaused(claimed.runId(), workerId, requireError(decision), retryDelay);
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
    void saveResult(UUID runId, Step step, @Nullable UUID logId, StepDecision.Row row, String detailsJson) {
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
                .param("step", step.id())
                .param("status", row.status().code())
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

    public UUID startAttempt(UUID runId, Step step, int attempt, String workerId) {
        return jdbc.sql("""
                        INSERT INTO gata_ingestion_step_log (run_id, step, attempt, status, worker_id)
                        VALUES (:runId, :step, :attempt, 'RUNNING', :workerId)
                        RETURNING id
                        """)
                .param("runId", runId)
                .param("step", step.id())
                .param("attempt", attempt)
                .param("workerId", workerId)
                .query(UUID.class)
                .single();
    }

    /**
     * Closes an attempt. The log status follows from the outcome ({@link AttemptOutcome#status()}).
     * Both are bound by their codes, the values the step log's CHECKs list.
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
                .param("status", outcome.status().code())
                .param("outcome", outcome.code())
                .param("error", error)
                .param("details", detailsJson)
                .update();
    }

    /**
     * Time from the start of attempt 1 of the step to now. The database clock is used for both ends,
     * so clock skew between GATA and Postgres can't distort it. A retriggered step starts a new
     * attempt 1, and the latest one counts.
     */
    public Optional<Duration> timeSinceFirstAttempt(UUID runId, Step step) {
        return jdbc.sql("""
                    SELECT extract(epoch FROM now() - started_at)
                    FROM gata_ingestion_step_log
                    WHERE run_id = :runId AND step = :step AND attempt = 1
                    ORDER BY started_at DESC
                    LIMIT 1
                    """)
                .param("runId", runId)
                .param("step", step.id())
                .query(Double.class)
                .optional()
                .map(seconds -> Duration.ofMillis(Math.round(seconds * 1000)));
    }

    /** Steps used in any step list, for the startup check that each has a handler. */
    public Set<Step> mappedSteps() {
        Set<Step> steps = EnumSet.noneOf(Step.class);
        jdbc.sql("SELECT DISTINCT unnest(steps) FROM gata_map_ingestion_steps")
                .query(Integer.class)
                .list()
                .forEach(id -> steps.add(Step.of(id)));
        return steps;
    }

    private boolean guarded(String sql, UUID runId, String workerId) {
        return jdbc.sql(sql).param("runId", runId).param("workerId", workerId).update() == 1;
    }
}
