-- GATA run status: the gata_run_status view, where every run is in the ingestion process.
-- Idempotent: can be run again without errors or duplicates.

-- One row per run, built on gata_step_progress (V1_08) and gata_run_times (V1_07). The state is
-- derived from the run's step, status, retry time, and hold, so it always agrees with what the
-- worker will do next; nothing extra is stored. Intervals are cut to whole seconds for reading;
-- gata_step_progress and gata_run_times keep the exact values.
--
-- Read it with: SELECT * FROM gata_run_status ORDER BY created DESC;   (psql: \x auto)

CREATE OR REPLACE VIEW gata_run_status AS
SELECT r.id                                                              AS run_id,
       p.id                                                              AS project_id,
       p.name                                                            AS project,
       d.id                                                              AS document_id,
       d.original_filename                                               AS document,
       v.version_no,
       r.run_no,
       CASE
           WHEN r.step_status = 'DONE' AND r.current_step = 100          THEN 'COMPLETED'
           WHEN r.step_status = 'FAILED'                                 THEN 'FAILED'
           WHEN r.step_status = 'RUNNING'                                THEN 'RUNNING'
           WHEN r.step_status = 'PENDING' AND r.next_attempt_at > now()  THEN 'RETRY_WAIT'
           WHEN r.step_status = 'DONE' AND r.hold_after_step IS NOT NULL
                AND r.steps[array_position(r.steps, r.current_step) + 1] > r.hold_after_step
                                                                         THEN 'HELD'
           ELSE 'QUEUED'
       END                                                               AS state,
       r.current_step                                                    AS step,
       s.code                                                            AS step_code,
       r.step_status,
       array_position(r.steps, r.current_step)                           AS step_position,
       cardinality(r.steps)                                              AS step_count,
       CASE WHEN r.step_status = 'DONE' AND r.current_step <> 100
            THEN r.steps[array_position(r.steps, r.current_step) + 1] END AS next_step,
       r.attempts,
       sp.progress_total                                                 AS items_total,
       sp.progress_done                                                  AS items_done,
       sp.progress_failed                                                AS items_failed,
       sp.percent,
       date_trunc('second', sp.elapsed)                                  AS step_elapsed,
       date_trunc('second', sp.remaining)                                AS step_remaining,
       sp.progress_last_item                                             AS last_item,
       date_trunc('second', sp.since_last_item)                          AS since_last_item,
       date_trunc('second', t.wall_clock)                                AS run_elapsed,
       date_trunc('second', t.waiting)                                   AS run_waiting,
       r.hold_after_step,
       r.refresh_mode,
       CASE WHEN r.step_status = 'PENDING' AND r.next_attempt_at > now()
            THEN date_trunc('second', r.next_attempt_at - now()) END     AS retry_in,
       r.error,
       r.created,
       r.completed_at
FROM gata_ingestion_runs r
JOIN gata_document_versions v ON v.id = r.version_id
JOIN gata_documents d ON d.id = v.document_id
JOIN gata_projects p ON p.id = d.project_id
JOIN gata_ingestion_steps s ON s.id = r.current_step
LEFT JOIN gata_step_progress sp ON sp.run_id = r.id AND sp.step = r.current_step
LEFT JOIN gata_run_times t ON t.run_id = r.id;

COMMENT ON VIEW gata_run_status IS
    'Where every run is in the ingestion process: its state, current step, item progress of a running model step, and times. One row per run.';
COMMENT ON COLUMN gata_run_status.run_id IS
    'Run.';
COMMENT ON COLUMN gata_run_status.project_id IS
    'Project of the document.';
COMMENT ON COLUMN gata_run_status.project IS
    'Project name.';
COMMENT ON COLUMN gata_run_status.document_id IS
    'Document of the run.';
COMMENT ON COLUMN gata_run_status.document IS
    'File name as uploaded.';
COMMENT ON COLUMN gata_run_status.version_no IS
    'Document version the run processes.';
COMMENT ON COLUMN gata_run_status.run_no IS
    'Run number within the version.';
COMMENT ON COLUMN gata_run_status.state IS
    'RUNNING (a worker is on the step), QUEUED (waiting for a free worker slot for its next step, or put back by a refresh), RETRY_WAIT (a temporary failure; see retry_in and error), HELD (stopped at hold_after_step until released), FAILED (stopped until retriggered; see error), or COMPLETED.';
COMMENT ON COLUMN gata_run_status.step IS
    'Current step id.';
COMMENT ON COLUMN gata_run_status.step_code IS
    'Current step code, for example table_extraction.';
COMMENT ON COLUMN gata_run_status.step_status IS
    'The run''s own step_status (PENDING, RUNNING, DONE, FAILED), from which state is derived.';
COMMENT ON COLUMN gata_run_status.step_position IS
    'Position of the current step in the run''s step list, from 1.';
COMMENT ON COLUMN gata_run_status.step_count IS
    'Number of steps in the run''s step list.';
COMMENT ON COLUMN gata_run_status.next_step IS
    'Step the run moves to when a worker claims it; NULL unless the current step is DONE and not the last.';
COMMENT ON COLUMN gata_run_status.attempts IS
    'Attempts of the current step.';
COMMENT ON COLUMN gata_run_status.items_total IS
    'Items the running attempt has to process (images in step 25, tables in step 27); NULL for other steps and when not running.';
COMMENT ON COLUMN gata_run_status.items_done IS
    'Items finished in the running attempt, failed ones included.';
COMMENT ON COLUMN gata_run_status.items_failed IS
    'Finished items that failed.';
COMMENT ON COLUMN gata_run_status.percent IS
    'items_done as a percentage of items_total.';
COMMENT ON COLUMN gata_run_status.step_elapsed IS
    'Time since the running attempt started.';
COMMENT ON COLUMN gata_run_status.step_remaining IS
    'Rough time to finish the running attempt, from the average time per finished item.';
COMMENT ON COLUMN gata_run_status.last_item IS
    'The item finished last, for example "Table 7-83 (213 rows, page 7-194)".';
COMMENT ON COLUMN gata_run_status.since_last_item IS
    'Time since an item last finished; growing well past the time per item means a slow or stuck model call.';
COMMENT ON COLUMN gata_run_status.run_elapsed IS
    'From creation to completion, or to now.';
COMMENT ON COLUMN gata_run_status.run_waiting IS
    'Time no step attempt was running: queued, retry backoff, or held.';
COMMENT ON COLUMN gata_run_status.hold_after_step IS
    'Step after which the run stops until released; NULL: no hold.';
COMMENT ON COLUMN gata_run_status.refresh_mode IS
    'Refresh the run was last given (STALE or ALL); NULL: never refreshed.';
COMMENT ON COLUMN gata_run_status.retry_in IS
    'Time until a run in RETRY_WAIT is tried again.';
COMMENT ON COLUMN gata_run_status.error IS
    'Last error of the current step.';
COMMENT ON COLUMN gata_run_status.created IS
    'When the run was created; order by it for newest first.';
COMMENT ON COLUMN gata_run_status.completed_at IS
    'When the run completed; NULL until then.';
