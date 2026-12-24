-- GATA views and the functions only views use. A Flyway repeatable migration: Flyway runs it again
-- after the versioned migrations whenever this file changes, so a view is changed by editing it here.
--
-- Everything is dropped first and created again, because CREATE OR REPLACE VIEW cannot drop,
-- rename, or reorder columns. Nothing outside this file may depend on these views or on
-- gata_error_signature: the CASCADE below would drop it.
--
-- Read the run states with: SELECT * FROM gata_run_status ORDER BY created DESC;   (psql: \x auto)

DROP VIEW IF EXISTS gata_llm_failure_facts, gata_step_result_facts, gata_item_facts, gata_attempt_facts, gata_run_facts, gata_chunk_images,
    gata_chunk_reference_targets, gata_run_status, gata_step_progress, gata_run_times, gata_run_step_times,
    v_gata_ingestion_details, v_gata_learning_sessions, v_gata_live_projects CASCADE;
DROP FUNCTION IF EXISTS gata_error_signature(TEXT) CASCADE;

-- ---------------------------------------------------------------------------
-- Error signatures
-- ---------------------------------------------------------------------------

-- The same failure shows up with a different run id, page, URL, or token count each time. The
-- signature removes those parts so identical problems group together. Computed when read rather
-- than stored, so a better rule here regroups the whole history at once.
--
-- In order: first line only (stack traces and response bodies follow it); URLs; UUIDs; quoted
-- strings; paths and object keys; hex; numbers, except a 4xx/5xx status after HTTP, status, or
-- code, or before its reason phrase ("503 Service Unavailable from POST ..."), because the status
-- is what tells a rejected request from a server that is down.
CREATE FUNCTION gata_error_signature(message TEXT) RETURNS TEXT
LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $fn$
SELECT CASE WHEN message IS NULL OR btrim(message) = '' THEN NULL ELSE
    left(btrim(regexp_replace(
        regexp_replace(
        regexp_replace(
        regexp_replace(
        regexp_replace(
        regexp_replace(
        regexp_replace(split_part(message, E'\n', 1),
            '\mhttps?://\S+', '<url>', 'g'),
            '[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}', '<id>', 'g'),
            '"[^"]*"', '"…"', 'g'),
            '[^\s"'',;:()<>\[\]]*/[^\s"'',;:()<>\[\]]*', '<path>', 'g'),
            '\m[0-9a-fA-F]*[0-9][0-9a-fA-F]*[a-fA-F][0-9a-fA-F]*\M', '<hex>', 'g'),
            '(?<!(?:HTTP|http|status|Status|code|Code)[ :=/]{1,2})\m(?![45]\d\d [A-Z][a-z])\d+(?:\.\d+)?\M', '<n>', 'g'),
            '\s+', ' ', 'g')), 200)
END
$fn$;

COMMENT ON FUNCTION gata_error_signature(TEXT) IS
    'Error message with its variable parts (URLs, ids, quoted values, paths, hex, numbers) replaced by placeholders, so the same failure groups together. Keeps a 4xx/5xx HTTP status. First line only, at most 200 characters.';

-- ---------------------------------------------------------------------------
-- Live projects
-- ---------------------------------------------------------------------------

-- The one definition of which projects work is done for. Every claim (runs, lane admission, source
-- syncs, learning analyses) reads it, so disabling or deleting a project or its customer stops all
-- of them, and a new claim only has to use it too.
CREATE VIEW v_gata_live_projects AS
SELECT p.id AS project_id,
       p.customer_id
FROM gata_projects p
JOIN gata_customers c ON c.id = p.customer_id
WHERE p.deleted_at IS NULL
  AND p.disabled_at IS NULL
  AND c.deleted_at IS NULL
  AND c.disabled_at IS NULL;

COMMENT ON VIEW v_gata_live_projects IS
    'Projects that work is done for: neither the project nor its customer is deleted or disabled. The worker, the source scheduler, and the learning job claim work only for these.';
COMMENT ON COLUMN v_gata_live_projects.project_id IS
    'Project.';
COMMENT ON COLUMN v_gata_live_projects.customer_id IS
    'Customer of the project.';

-- ---------------------------------------------------------------------------
-- Runs
-- ---------------------------------------------------------------------------

CREATE VIEW v_gata_ingestion_details AS
SELECT c.id                                    AS customer_id,
       c.name                                  AS customer_name,
       c.object_name                           AS customer_object_name,
       p.id                                    AS project_id,
       p.name                                  AS project_name,
       p.object_name                           AS project_object_name,
       d.id                                    AS document_id,
       d.original_filename,
       d.file_ext,
       d.object_name                           AS document_object_name,
       v.id                                    AS version_id,
       v.version_no,
       v.sha256,
       v.size_bytes,
       r.id                                    AS run_id,
       r.run_no,
       r.current_step,
       s.code                                  AS current_step_code,
       r.step_status,
       r.attempts,
       r.error,
       coalesce(r.id = d.active_run_id, false) AS is_active,
       r.object_prefix,
       r.created                               AS run_created,
       r.updated                               AS run_updated,
       r.completed_at,
       r.hold_after_step,
       coalesce(r.hold_after_step IS NOT NULL
                AND r.step_status = 'DONE'
                AND r.current_step <> gata_last_step()
                AND r.steps[array_position(r.steps, r.current_step) + 1] > r.hold_after_step,
                false)                         AS is_held,
       r.extraction_profile_id,
       r.lane,
       r.lane_entered_at
FROM gata_ingestion_runs r
JOIN gata_document_versions v ON v.id = r.version_id
JOIN gata_documents d         ON d.id = v.document_id
JOIN gata_projects p          ON p.id = d.project_id
JOIN gata_customers c         ON c.id = p.customer_id
JOIN gata_ingestion_steps s   ON s.id = r.current_step
WHERE c.deleted_at IS NULL
  AND p.deleted_at IS NULL;

COMMENT ON VIEW v_gata_ingestion_details IS
    'One row per ingestion run with its customer, project, document, version, and current step. Excludes soft-deleted customers and projects.';
COMMENT ON COLUMN v_gata_ingestion_details.current_step_code IS
    'Code of the step the run is on.';
COMMENT ON COLUMN v_gata_ingestion_details.is_active IS
    'True when this run is the document''s active run (the one retrieval uses).';
COMMENT ON COLUMN v_gata_ingestion_details.hold_after_step IS
    'Step after which the run stops until released; NULL when the run does not stop.';
COMMENT ON COLUMN v_gata_ingestion_details.is_held IS
    'True when the run finished every step up to its hold point and waits to be released.';
COMMENT ON COLUMN v_gata_ingestion_details.extraction_profile_id IS
    'Profile version extraction used for the run, once step 400 has started.';
COMMENT ON COLUMN v_gata_ingestion_details.lane IS
    'Lane the run is in (gata.worker.lanes), holding one of its slots; NULL when it is in none, including while it waits to enter one.';
COMMENT ON COLUMN v_gata_ingestion_details.lane_entered_at IS
    'When the run entered its lane; NULL when it is in none.';

-- Step timing, from gata_ingestion_step_log, which has one row per attempt with its start and end.
-- Durations of attempts still RUNNING count up to now(), so a step in progress shows its time so
-- far. Times are kept as intervals; extract(epoch FROM ...) gives seconds.
CREATE VIEW gata_run_step_times AS
SELECT l.run_id,
       d.id                                                                 AS document_id,
       d.project_id,
       d.original_filename,
       v.version_no,
       r.run_no,
       l.step,
       s.code                                                               AS step_code,
       count(*)                                                             AS attempts,
       count(*) FILTER (WHERE l.status = 'FAILED')                          AS failed_attempts,
       bool_or(l.status = 'RUNNING')                                        AS running,
       sum(coalesce(l.finished_at, now()) - l.started_at)                   AS total_time,
       sum(l.finished_at - l.started_at) FILTER (WHERE l.status = 'DONE')   AS done_time,
       min(l.started_at)                                                    AS first_started,
       max(l.finished_at)                                                   AS last_finished
FROM gata_ingestion_step_log l
JOIN gata_ingestion_steps s ON s.id = l.step
JOIN gata_ingestion_runs r ON r.id = l.run_id
JOIN gata_document_versions v ON v.id = r.version_id
JOIN gata_documents d ON d.id = v.document_id
GROUP BY l.run_id, d.id, d.project_id, d.original_filename, v.version_no, r.run_no, l.step, s.code;

COMMENT ON VIEW gata_run_step_times IS
    'Time each step of each run took, from gata_ingestion_step_log: one row per run and step, all attempts together.';
COMMENT ON COLUMN gata_run_step_times.run_id IS
    'Run.';
COMMENT ON COLUMN gata_run_step_times.document_id IS
    'Document of the run.';
COMMENT ON COLUMN gata_run_step_times.project_id IS
    'Project of the document.';
COMMENT ON COLUMN gata_run_step_times.original_filename IS
    'File name as uploaded.';
COMMENT ON COLUMN gata_run_step_times.version_no IS
    'Document version the run processes.';
COMMENT ON COLUMN gata_run_step_times.run_no IS
    'Run number within the version.';
COMMENT ON COLUMN gata_run_step_times.step IS
    'Step id.';
COMMENT ON COLUMN gata_run_step_times.step_code IS
    'Step code, for example table_extraction.';
COMMENT ON COLUMN gata_run_step_times.attempts IS
    'Attempts made, including failed and retried ones.';
COMMENT ON COLUMN gata_run_step_times.failed_attempts IS
    'Attempts that failed, including those whose worker lost its lease.';
COMMENT ON COLUMN gata_run_step_times.running IS
    'True while an attempt of the step is running.';
COMMENT ON COLUMN gata_run_step_times.total_time IS
    'Time spent in all attempts; a running attempt counts up to now.';
COMMENT ON COLUMN gata_run_step_times.done_time IS
    'Time of the attempt that finished the step; NULL until it is done.';
COMMENT ON COLUMN gata_run_step_times.first_started IS
    'When the first attempt started.';
COMMENT ON COLUMN gata_run_step_times.last_finished IS
    'When the last finished attempt ended; NULL while only a running attempt exists.';

CREATE VIEW gata_run_times AS
SELECT r.id                                                                 AS run_id,
       d.id                                                                 AS document_id,
       d.project_id,
       d.original_filename,
       v.version_no,
       r.run_no,
       r.current_step,
       r.step_status,
       r.created,
       r.completed_at,
       coalesce(r.completed_at, now()) - r.created                          AS wall_clock,
       coalesce(sum(coalesce(l.finished_at, now()) - l.started_at), interval '0')
                                                                            AS in_steps,
       (coalesce(r.completed_at, now()) - r.created)
           - coalesce(sum(coalesce(l.finished_at, now()) - l.started_at), interval '0')
                                                                            AS waiting
FROM gata_ingestion_runs r
JOIN gata_document_versions v ON v.id = r.version_id
JOIN gata_documents d ON d.id = v.document_id
LEFT JOIN gata_ingestion_step_log l ON l.run_id = r.id
GROUP BY r.id, d.id, d.project_id, d.original_filename, v.version_no, r.run_no, r.current_step,
         r.step_status, r.created, r.completed_at;

COMMENT ON VIEW gata_run_times IS
    'Wall-clock time of each run split into time in step attempts and time waiting: queued for a free worker slot, retry backoff, or a hold.';
COMMENT ON COLUMN gata_run_times.run_id IS
    'Run.';
COMMENT ON COLUMN gata_run_times.document_id IS
    'Document of the run.';
COMMENT ON COLUMN gata_run_times.project_id IS
    'Project of the document.';
COMMENT ON COLUMN gata_run_times.original_filename IS
    'File name as uploaded.';
COMMENT ON COLUMN gata_run_times.version_no IS
    'Document version the run processes.';
COMMENT ON COLUMN gata_run_times.run_no IS
    'Run number within the version.';
COMMENT ON COLUMN gata_run_times.current_step IS
    'Step the run is at.';
COMMENT ON COLUMN gata_run_times.step_status IS
    'Status of the current step: PENDING, RUNNING, DONE, or FAILED.';
COMMENT ON COLUMN gata_run_times.created IS
    'When the run was created.';
COMMENT ON COLUMN gata_run_times.completed_at IS
    'When the run reached step 1000; NULL until then.';
COMMENT ON COLUMN gata_run_times.wall_clock IS
    'From creation to completion, or to now for a run not completed.';
COMMENT ON COLUMN gata_run_times.in_steps IS
    'Time spent in step attempts, failed ones included.';
COMMENT ON COLUMN gata_run_times.waiting IS
    'wall_clock minus in_steps: time no attempt was running. Large values point at worker concurrency limits, retry backoff, or a hold, not at slow steps.';

-- Running attempts with their progress. The estimate assumes the remaining items take as long as
-- the finished ones did on average, setup time included, so it is rough early in an attempt.
CREATE VIEW gata_step_progress AS
SELECT l.run_id,
       d.id                                                                 AS document_id,
       d.project_id,
       d.original_filename,
       l.step,
       s.code                                                               AS step_code,
       l.attempt,
       l.started_at,
       now() - l.started_at                                                 AS elapsed,
       l.progress_total,
       l.progress_done,
       l.progress_failed,
       CASE WHEN l.progress_total > 0
            THEN round(100.0 * l.progress_done / l.progress_total, 1) END   AS percent,
       CASE WHEN l.progress_done > 0
            THEN (now() - l.started_at) / l.progress_done END               AS per_item,
       CASE WHEN l.progress_done > 0 AND l.progress_total IS NOT NULL
            THEN (now() - l.started_at) / l.progress_done
                 * greatest(l.progress_total - l.progress_done, 0) END      AS remaining,
       l.progress_last_item,
       now() - coalesce(l.progress_updated_at, l.started_at)                AS since_last_item
FROM gata_ingestion_step_log l
JOIN gata_ingestion_steps s ON s.id = l.step
JOIN gata_ingestion_runs r ON r.id = l.run_id
JOIN gata_document_versions v ON v.id = r.version_id
JOIN gata_documents d ON d.id = v.document_id
WHERE l.status = 'RUNNING';

COMMENT ON VIEW gata_step_progress IS
    'Step attempts running now, with item progress for steps that report it (300 image descriptions, 320 table descriptions) and a rough time remaining.';
COMMENT ON COLUMN gata_step_progress.run_id IS
    'Run.';
COMMENT ON COLUMN gata_step_progress.document_id IS
    'Document of the run.';
COMMENT ON COLUMN gata_step_progress.project_id IS
    'Project of the document.';
COMMENT ON COLUMN gata_step_progress.original_filename IS
    'File name as uploaded.';
COMMENT ON COLUMN gata_step_progress.step IS
    'Step id.';
COMMENT ON COLUMN gata_step_progress.step_code IS
    'Step code, for example image_description.';
COMMENT ON COLUMN gata_step_progress.attempt IS
    'Attempt number of the running attempt.';
COMMENT ON COLUMN gata_step_progress.started_at IS
    'When the attempt started.';
COMMENT ON COLUMN gata_step_progress.elapsed IS
    'Time since the attempt started.';
COMMENT ON COLUMN gata_step_progress.progress_total IS
    'Items the attempt has to process; NULL for steps that do not report progress, or before the step has counted them.';
COMMENT ON COLUMN gata_step_progress.progress_done IS
    'Items finished, failed ones included.';
COMMENT ON COLUMN gata_step_progress.progress_failed IS
    'Finished items that failed.';
COMMENT ON COLUMN gata_step_progress.percent IS
    'progress_done as a percentage of progress_total.';
COMMENT ON COLUMN gata_step_progress.per_item IS
    'Average time per finished item, setup time included.';
COMMENT ON COLUMN gata_step_progress.remaining IS
    'Rough time to finish: per_item times the items left.';
COMMENT ON COLUMN gata_step_progress.progress_last_item IS
    'The item finished last.';
COMMENT ON COLUMN gata_step_progress.since_last_item IS
    'Time since an item last finished (or since the attempt started, before the first one).';

-- One row per run, built on gata_step_progress and gata_run_times. The state is derived from the
-- run's step, status, retry time, and hold, so it always agrees with what the worker will do next;
-- nothing extra is stored. Intervals are cut to whole seconds for reading; gata_step_progress and
-- gata_run_times keep the exact values.
--
-- A run of a disabled project is DISABLED wherever it would otherwise be claimed: queued, waiting to
-- retry, or RUNNING with an expired lease (its worker stopped, and no other will take it over). A
-- step still running stays RUNNING, and a held run stays HELD, because enabling does not release it.
-- Runs of deleted projects are left out: no worker claims them, and nobody can open them.
CREATE VIEW gata_run_status AS
SELECT r.id                                                              AS run_id,
       p.id                                                              AS project_id,
       p.name                                                            AS project,
       d.id                                                              AS document_id,
       d.original_filename                                               AS document,
       v.version_no,
       r.run_no,
       CASE
           WHEN r.step_status = 'DONE' AND r.current_step = gata_last_step()
                AND g.gap_steps IS NOT NULL                              THEN 'COMPLETED_WITH_GAPS'
           WHEN r.step_status = 'DONE' AND r.current_step = gata_last_step() THEN 'COMPLETED'
           WHEN r.step_status = 'FAILED'                                 THEN 'FAILED'
           WHEN r.step_status = 'RUNNING'
                AND (lp.project_id IS NOT NULL OR r.lease_expires_at >= now())
                                                                         THEN 'RUNNING'
           WHEN r.step_status = 'DONE' AND r.hold_after_step IS NOT NULL
                AND r.steps[array_position(r.steps, r.current_step) + 1] > r.hold_after_step
                                                                         THEN 'HELD'
           WHEN lp.project_id IS NULL                                    THEN 'DISABLED'
           WHEN r.step_status = 'PENDING' AND r.next_attempt_at > now()  THEN 'RETRY_WAIT'
           ELSE 'QUEUED'
       END                                                               AS state,
       r.current_step                                                    AS step,
       s.code                                                            AS step_code,
       r.step_status,
       array_position(r.steps, r.current_step)                           AS step_position,
       cardinality(r.steps)                                              AS step_count,
       CASE WHEN r.step_status = 'DONE' AND r.current_step <> gata_last_step()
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
       CASE WHEN r.step_status = 'PENDING' AND r.next_attempt_at > now() AND lp.project_id IS NOT NULL
            THEN date_trunc('second', r.next_attempt_at - now()) END     AS retry_in,
       r.error,
       r.created,
       r.completed_at,
       coalesce(g.gap_steps, '{}')                                       AS gap_steps
FROM gata_ingestion_runs r
JOIN gata_document_versions v ON v.id = r.version_id
JOIN gata_documents d ON d.id = v.document_id
JOIN gata_projects p ON p.id = d.project_id
JOIN gata_customers c ON c.id = p.customer_id
JOIN gata_ingestion_steps s ON s.id = r.current_step
LEFT JOIN v_gata_live_projects lp ON lp.project_id = p.id
LEFT JOIN gata_step_progress sp ON sp.run_id = r.id AND sp.step = r.current_step
LEFT JOIN gata_run_times t ON t.run_id = r.id
LEFT JOIN LATERAL (SELECT array_agg(res.step ORDER BY res.step) AS gap_steps
                   FROM gata_run_step_results res
                   WHERE res.ingestion_run_id = r.id
                     AND res.status IN ('PARTIAL', 'SKIPPED')) g ON true
WHERE p.deleted_at IS NULL
  AND c.deleted_at IS NULL;

COMMENT ON VIEW gata_run_status IS
    'Where every run is in the ingestion process: its state, current step, item progress of a running model step, and times. One row per run. Excludes runs of deleted customers and projects.';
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
    'RUNNING (a worker is on the step), QUEUED (waiting for a free worker slot for its next step, or put back by a refresh), RETRY_WAIT (a temporary failure; see retry_in and error), HELD (stopped at hold_after_step until released), DISABLED (its project or customer is disabled; goes on from the same step once enabled), FAILED (stopped until retriggered; see error), COMPLETED, or COMPLETED_WITH_GAPS (completed and searchable, with a PARTIAL or SKIPPED step result; see gap_steps).';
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
    'Items the running attempt has to process (images in step 300, tables in step 320); NULL for other steps and when not running.';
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
COMMENT ON COLUMN gata_run_status.gap_steps IS
    'Steps whose result in gata_run_step_results is PARTIAL or SKIPPED, in step order; empty when there are none. A refresh in FAILED mode from such a step fills its gap.';

-- ---------------------------------------------------------------------------
-- Chunks
-- ---------------------------------------------------------------------------

-- Targets as of now: a DOCUMENT reference resolves to the one other document of the project whose
-- active run prints that id, so a volume ingested later is found without re-chunking. Two documents
-- printing the same id leave it unresolved.
CREATE VIEW gata_chunk_reference_targets AS
SELECT r.chunk_id,
       c.project_id,
       c.document_id,
       c.ingestion_run_id,
       r.kind,
       r.label,
       CASE
           WHEN r.kind = 'DOCUMENT' THEN CASE WHEN t.matches = 1 THEN t.document_id END
           WHEN r.target_section_no IS NOT NULL THEN c.document_id
       END AS target_document_id,
       r.target_section_no,
       r.target_element_index
FROM gata_chunk_references r
JOIN gata_chunks c ON c.id = r.chunk_id
LEFT JOIN LATERAL (
    SELECT (array_agg(d.id ORDER BY d.id))[1] AS document_id, count(*) AS matches
    FROM gata_documents d
    JOIN gata_ingestion_runs ir ON ir.id = d.active_run_id
    WHERE r.kind = 'DOCUMENT'
      AND d.project_id = c.project_id
      AND d.id <> c.document_id
      AND upper(ir.printed_document_id) = upper(r.label)
) t ON true;

COMMENT ON VIEW gata_chunk_reference_targets IS
    'gata_chunk_references with the document each resolves to now: the chunk''s own document for a resolved SECTION, TABLE, or FIGURE; for DOCUMENT, the one other document of the project whose active run prints the label as its id. target_document_id is NULL when unresolved or ambiguous.';

-- Images that come with a chunk when it is retrieved: the figure a FIGURE chunk describes, figures
-- whose element is in a chunk (a caption in the text, an image read as a table), the drawing of a
-- drawing table, and figures the chunk's text names ("see Figure 3-5"). Read by search results and
-- by the release export, so both show the same pictures.
CREATE VIEW gata_chunk_images AS
WITH links AS (
    -- The chunk's own elements. A FIGURE chunk's element is the figure it describes.
    SELECT c.id AS chunk_id,
           c.ingestion_run_id,
           e.element_index,
           CASE WHEN c.kind = 'FIGURE' THEN 'DESCRIBES' ELSE 'CONTAINS' END AS via,
           CASE WHEN c.kind = 'FIGURE' THEN 1 ELSE 2 END AS via_rank
    FROM gata_chunks c
    CROSS JOIN LATERAL unnest(c.element_indexes) AS e (element_index)
    UNION ALL
    -- A drawing table's chunks hold the table's elements; the drawing is a separate image.
    SELECT c.id, c.ingestion_run_id, t.figure_element_index, 'DRAWING', 2
    FROM gata_chunks c
    JOIN gata_tables t ON t.id = c.table_id
    WHERE c.kind = 'DRAWING'
      AND t.figure_element_index IS NOT NULL
    UNION ALL
    -- Figures the text names, resolved within the chunk's own document by step 400.
    SELECT r.chunk_id, c.ingestion_run_id, r.target_element_index, 'REFERENCES', 3
    FROM gata_chunk_references r
    JOIN gata_chunks c ON c.id = r.chunk_id
    WHERE r.kind = 'FIGURE'
      AND r.target_element_index IS NOT NULL
)
SELECT DISTINCT ON (l.chunk_id, i.id)
       l.chunk_id,
       i.id AS image_id,
       l.ingestion_run_id,
       i.element_index,
       l.via,
       l.via_rank,
       i.image_key,
       i.page_idx,
       i.caption,
       i.title,
       i.kind,
       i.width,
       i.height
FROM links l
JOIN gata_images i ON i.ingestion_run_id = l.ingestion_run_id
                  AND i.element_index = l.element_index
WHERE i.status <> 'SKIPPED'
  AND i.decorative IS NOT TRUE
ORDER BY l.chunk_id, i.id, l.via_rank;

COMMENT ON VIEW gata_chunk_images IS
    'Images that come with a chunk, once per chunk and image at the strongest link: DESCRIBES (a FIGURE chunk''s own figure), CONTAINS (an image element in the chunk: a caption in the text, an image read as a table), DRAWING (the drawing of a drawing table), REFERENCES (a figure the text names, in the same document). Skipped images (too small) and decorative ones are left out; FAILED images are kept, since the picture is still worth showing without a description. Read by search results and the release export.';
COMMENT ON COLUMN gata_chunk_images.chunk_id IS
    'Chunk the image comes with.';
COMMENT ON COLUMN gata_chunk_images.image_id IS
    'gata_images row of the image.';
COMMENT ON COLUMN gata_chunk_images.ingestion_run_id IS
    'Run of the chunk and the image.';
COMMENT ON COLUMN gata_chunk_images.element_index IS
    'MinerU element of the image; orders a chunk''s images in document order.';
COMMENT ON COLUMN gata_chunk_images.via IS
    'How the chunk links to the image: DESCRIBES, CONTAINS, DRAWING, or REFERENCES.';
COMMENT ON COLUMN gata_chunk_images.via_rank IS
    'Strength of the link, 1 strongest (DESCRIBES), 2 (CONTAINS, DRAWING), 3 (REFERENCES); orders a chunk''s images and picks the link when an image is reached more than one way.';
COMMENT ON COLUMN gata_chunk_images.image_key IS
    'Bucket-relative object key of the image file. Served by GET /api/v1/images/{id}; not returned to clients.';
COMMENT ON COLUMN gata_chunk_images.page_idx IS
    'Page of the image (0-based); NULL for an uploaded image.';
COMMENT ON COLUMN gata_chunk_images.caption IS
    'Caption MinerU linked to the image, if any.';
COMMENT ON COLUMN gata_chunk_images.title IS
    'Short label written by the vision model; NULL when the image was not described.';
COMMENT ON COLUMN gata_chunk_images.kind IS
    'Image category chosen by the vision model (DIAGRAM, SCHEMATIC, PHOTO, ...); NULL when not described.';
COMMENT ON COLUMN gata_chunk_images.width IS
    'Width in pixels, if known.';
COMMENT ON COLUMN gata_chunk_images.height IS
    'Height in pixels, if known.';

-- ---------------------------------------------------------------------------
-- Metrics fact views (/api/v1/metrics)
-- ---------------------------------------------------------------------------

-- One row per run with its tenant, outcome, times, and size. A FAILED run ends when it was marked
-- failed (its updated time; nothing touches a failed run until it is retriggered), so its wall
-- clock does not keep growing as gata_run_times' does.
CREATE VIEW gata_run_facts AS
SELECT r.id                                                       AS run_id,
       c.id                                                       AS customer_id,
       c.name                                                     AS customer,
       p.id                                                       AS project_id,
       p.name                                                     AS project,
       d.id                                                       AS document_id,
       d.original_filename                                        AS document,
       d.file_ext,
       v.version_no,
       r.run_no,
       v.size_bytes,
       CASE
           WHEN r.completed_at IS NOT NULL THEN 'COMPLETED'
           WHEN r.step_status = 'FAILED'   THEN 'FAILED'
           ELSE 'OPEN'
       END                                                        AS outcome,
       CASE WHEN r.step_status = 'FAILED' THEN r.current_step END AS failed_step,
       CASE WHEN r.step_status = 'FAILED' THEN r.error END        AS error,
       r.created,
       CASE
           WHEN r.completed_at IS NOT NULL THEN r.completed_at
           WHEN r.step_status = 'FAILED'   THEN r.updated
       END                                                        AS ended_at,
       coalesce(r.completed_at,
                CASE WHEN r.step_status = 'FAILED' THEN r.updated END,
                now()) - r.created                                AS wall_clock,
       coalesce(a.in_steps, interval '0')                         AS in_steps,
       greatest(coalesce(r.completed_at,
                         CASE WHEN r.step_status = 'FAILED' THEN r.updated END,
                         now()) - r.created
                - coalesce(a.in_steps, interval '0'), interval '0') AS waiting,
       coalesce(a.attempts, 0)                                    AS attempts,
       coalesce(k.chunks, 0)                                      AS chunks,
       k.pages,
       coalesce(g.gap_steps, '{}')                                AS gap_steps,
       r.completed_at IS NOT NULL AND g.gap_steps IS NOT NULL     AS has_gaps
FROM gata_ingestion_runs r
JOIN gata_document_versions v ON v.id = r.version_id
JOIN gata_documents d ON d.id = v.document_id
JOIN gata_projects p ON p.id = d.project_id
JOIN gata_customers c ON c.id = p.customer_id
LEFT JOIN LATERAL (SELECT sum(coalesce(l.finished_at, now()) - l.started_at) AS in_steps,
                          count(*)                                           AS attempts
                   FROM gata_ingestion_step_log l
                   WHERE l.run_id = r.id) a ON true
LEFT JOIN LATERAL (SELECT count(*)                  AS chunks,
                          max(ch.last_page_idx) + 1 AS pages
                   FROM gata_chunks ch
                   WHERE ch.ingestion_run_id = r.id) k ON true
LEFT JOIN LATERAL (SELECT array_agg(res.step ORDER BY res.step) AS gap_steps
                   FROM gata_run_step_results res
                   WHERE res.ingestion_run_id = r.id
                     AND res.status IN ('PARTIAL', 'SKIPPED')) g ON true
WHERE c.deleted_at IS NULL
  AND p.deleted_at IS NULL;

COMMENT ON VIEW gata_run_facts IS
    'One row per run of a live customer and project, for metrics: tenant, document, outcome, times, attempts, chunks, and pages. Filter by created for runs started in a period, by ended_at for runs finished in it.';
COMMENT ON COLUMN gata_run_facts.outcome IS
    'COMPLETED, FAILED (stopped until retriggered), or OPEN (running, queued, waiting for a retry, or held). A COMPLETED run may have gaps; see has_gaps.';
COMMENT ON COLUMN gata_run_facts.gap_steps IS
    'Steps whose result is PARTIAL or SKIPPED, in step order; empty when there are none.';
COMMENT ON COLUMN gata_run_facts.has_gaps IS
    'True for a COMPLETED run with a PARTIAL or SKIPPED step: complete with gaps.';
COMMENT ON COLUMN gata_run_facts.failed_step IS
    'Step a FAILED run stopped on; NULL otherwise.';
COMMENT ON COLUMN gata_run_facts.error IS
    'Error that stopped a FAILED run; NULL otherwise.';
COMMENT ON COLUMN gata_run_facts.ended_at IS
    'When the run completed or was marked FAILED; NULL while OPEN.';
COMMENT ON COLUMN gata_run_facts.wall_clock IS
    'From creation to ended_at, or to now while OPEN.';
COMMENT ON COLUMN gata_run_facts.in_steps IS
    'Time in step attempts, failed and retried ones included: what workers spent on the run.';
COMMENT ON COLUMN gata_run_facts.waiting IS
    'wall_clock minus in_steps: queued for a worker slot, retry backoff, or held.';
COMMENT ON COLUMN gata_run_facts.attempts IS
    'Step attempts of the run, all steps together.';
COMMENT ON COLUMN gata_run_facts.chunks IS
    'Chunks the run wrote.';
COMMENT ON COLUMN gata_run_facts.pages IS
    'Pages, from the last page any chunk covers; NULL before step 400 has written chunks.';

-- One row per step attempt with its tenant and error signature.
CREATE VIEW gata_attempt_facts AS
SELECT l.id                                             AS attempt_id,
       l.run_id,
       c.id                                             AS customer_id,
       c.name                                           AS customer,
       p.id                                             AS project_id,
       p.name                                           AS project,
       d.id                                             AS document_id,
       d.original_filename                              AS document,
       d.file_ext,
       l.step,
       s.code                                           AS step_code,
       l.attempt,
       l.status,
       l.outcome,
       l.outcome IN ('FAIL', 'GAVE_UP')                 AS terminal,
       l.outcome IN ('LEASE_LOST', 'INTERRUPTED', 'PAUSED') AS infrastructure,
       l.worker_id,
       l.started_at,
       l.finished_at,
       coalesce(l.finished_at, now()) - l.started_at    AS duration,
       l.progress_total,
       l.progress_done,
       l.progress_failed,
       l.error,
       gata_error_signature(l.error)                    AS error_signature
FROM gata_ingestion_step_log l
JOIN gata_ingestion_steps s ON s.id = l.step
JOIN gata_ingestion_runs r ON r.id = l.run_id
JOIN gata_document_versions v ON v.id = r.version_id
JOIN gata_documents d ON d.id = v.document_id
JOIN gata_projects p ON p.id = d.project_id
JOIN gata_customers c ON c.id = p.customer_id
WHERE c.deleted_at IS NULL
  AND p.deleted_at IS NULL;

COMMENT ON VIEW gata_attempt_facts IS
    'One row per step attempt of a live customer and project, with its outcome, duration, and error signature. Filter by started_at for a period.';
COMMENT ON COLUMN gata_attempt_facts.terminal IS
    'True when the attempt stopped the run (outcome FAIL or GAVE_UP).';
COMMENT ON COLUMN gata_attempt_facts.infrastructure IS
    'True when the attempt ended because of the worker or a service, not the document (LEASE_LOST, INTERRUPTED, PAUSED).';
COMMENT ON COLUMN gata_attempt_facts.duration IS
    'Time of the attempt; a running attempt counts up to now.';
COMMENT ON COLUMN gata_attempt_facts.error_signature IS
    'gata_error_signature(error): the error with its variable parts replaced, for grouping.';

-- One row per item a model step worked on: images (300), table pages read again (310), tables (320),
-- context lines (500), and question sets (600). Each table keeps only its latest result per item, so
-- a FAILED row is an item that is still failed, not every failure there ever was.
CREATE VIEW gata_item_facts AS
SELECT i.run_id,
       c.id                               AS customer_id,
       c.name                             AS customer,
       p.id                               AS project_id,
       p.name                             AS project,
       d.id                               AS document_id,
       d.original_filename                AS document,
       i.step,
       s.code                             AS step_code,
       i.item_kind,
       i.status,
       i.model,
       i.model_call,
       i.duration_ms,
       i.output_tokens,
       i.error,
       gata_error_signature(i.error)      AS error_signature,
       i.at
FROM (SELECT ingestion_run_id AS run_id, 300 AS step, 'IMAGE' AS item_kind,
             CASE status WHEN 'DESCRIBED' THEN 'DONE' ELSE status END AS status,
             model, duration_ms IS NOT NULL AS model_call, duration_ms, output_tokens, error, updated AS at
      FROM gata_images
      UNION ALL
      SELECT ingestion_run_id, 310, 'TABLE_PAGE',
             CASE status WHEN 'READ' THEN 'DONE' ELSE status END,
             model, duration_ms IS NOT NULL, duration_ms, output_tokens, error, updated
      FROM gata_table_extractions
      UNION ALL
      SELECT ingestion_run_id, 320, 'TABLE',
             CASE description_status WHEN 'DESCRIBED' THEN 'DONE' ELSE description_status END,
             model, duration_ms IS NOT NULL, duration_ms, output_tokens, error, updated
      FROM gata_tables
      WHERE description_status <> 'PENDING'
      UNION ALL
      SELECT ingestion_run_id, 500, 'CHUNK_CONTEXT', status,
             model, reused_from IS NULL, CASE WHEN reused_from IS NULL THEN duration_ms END, output_tokens, error,
             created
      FROM gata_chunk_contexts
      UNION ALL
      SELECT ingestion_run_id, 600, 'QUESTION_SET', status,
             model, reused_from IS NULL, CASE WHEN reused_from IS NULL THEN duration_ms END, output_tokens, error,
             created
      FROM gata_chunk_question_sets) i
JOIN gata_ingestion_steps s ON s.id = i.step
JOIN gata_ingestion_runs r ON r.id = i.run_id
JOIN gata_document_versions v ON v.id = r.version_id
JOIN gata_documents d ON d.id = v.document_id
JOIN gata_projects p ON p.id = d.project_id
JOIN gata_customers c ON c.id = p.customer_id
WHERE c.deleted_at IS NULL
  AND p.deleted_at IS NULL;

COMMENT ON VIEW gata_item_facts IS
    'One row per item a model step worked on (IMAGE 300, TABLE_PAGE 310, TABLE 320, CHUNK_CONTEXT 500, QUESTION_SET 600) with its status, model time, and error signature. Only the latest result of each item is kept, so FAILED rows are items still failed. Filter by at for a period.';
COMMENT ON COLUMN gata_item_facts.item_kind IS
    'IMAGE, TABLE_PAGE, TABLE, CHUNK_CONTEXT, or QUESTION_SET.';
COMMENT ON COLUMN gata_item_facts.status IS
    'DONE, SKIPPED (images and tables not sent to the model), or FAILED.';
COMMENT ON COLUMN gata_item_facts.model_call IS
    'True when the item was sent to the model; false for skipped, copied, or reused results.';
COMMENT ON COLUMN gata_item_facts.duration_ms IS
    'Time in model calls for the item; NULL when no call was made.';
COMMENT ON COLUMN gata_item_facts.output_tokens IS
    'Output tokens the server reported. Images and tables record them only for failed answers; context lines and question sets for every call.';
COMMENT ON COLUMN gata_item_facts.at IS
    'When the result was written: updated for images and tables, created for context lines and question sets.';

-- One row per step result of a run, with its tenant and the run's creation time, so coverage is
-- counted over the runs started in a period like the run metrics are.
CREATE VIEW gata_step_result_facts AS
SELECT res.ingestion_run_id                AS run_id,
       c.id                                AS customer_id,
       p.id                                AS project_id,
       d.id                                AS document_id,
       res.step,
       s.code                              AS step_code,
       res.status,
       res.items_total,
       res.items_ok,
       res.items_failed,
       res.items_skipped,
       res.coverage,
       res.error,
       gata_error_signature(res.error)     AS error_signature,
       r.created                           AS run_created,
       res.updated
FROM gata_run_step_results res
JOIN gata_ingestion_steps s ON s.id = res.step
JOIN gata_ingestion_runs r ON r.id = res.ingestion_run_id
JOIN gata_document_versions v ON v.id = r.version_id
JOIN gata_documents d ON d.id = v.document_id
JOIN gata_projects p ON p.id = d.project_id
JOIN gata_customers c ON c.id = p.customer_id
WHERE c.deleted_at IS NULL
  AND p.deleted_at IS NULL;

COMMENT ON VIEW gata_step_result_facts IS
    'One row per step result (gata_run_step_results) of a live customer and project, for coverage metrics. Filter by run_created for runs started in a period.';
COMMENT ON COLUMN gata_step_result_facts.status IS
    'DONE, PARTIAL, SKIPPED, or FAILED.';
COMMENT ON COLUMN gata_step_result_facts.coverage IS
    'items_ok / (items_total - items_skipped), 1 when the step had nothing to process; NULL for steps without items.';
COMMENT ON COLUMN gata_step_result_facts.error_signature IS
    'gata_error_signature(error), for grouping why steps were skipped or failed.';
COMMENT ON COLUMN gata_step_result_facts.run_created IS
    'When the run was created.';

-- One row per failed model call that is still failed, with its tenant. The request and response
-- stay in gata_llm_failures; metrics only count.
CREATE VIEW gata_llm_failure_facts AS
SELECT f.id                       AS failure_id,
       f.ingestion_run_id         AS run_id,
       c.id                       AS customer_id,
       p.id                       AS project_id,
       d.id                       AS document_id,
       f.step,
       s.code                     AS step_code,
       f.item_type,
       f.item_key,
       f.call_no,
       f.kind,
       f.model,
       f.duration_ms,
       (f.response ->> 'completionTokens')::integer AS completion_tokens,
       f.created
FROM gata_llm_failures f
JOIN gata_ingestion_steps s ON s.id = f.step
JOIN gata_ingestion_runs r ON r.id = f.ingestion_run_id
JOIN gata_document_versions v ON v.id = r.version_id
JOIN gata_documents d ON d.id = v.document_id
JOIN gata_projects p ON p.id = d.project_id
JOIN gata_customers c ON c.id = p.customer_id
WHERE c.deleted_at IS NULL
  AND p.deleted_at IS NULL;

COMMENT ON VIEW gata_llm_failure_facts IS
    'One row per failed model call still recorded in gata_llm_failures, of a live customer and project, for failure metrics by step, kind and model. Filter by created for a period.';
COMMENT ON COLUMN gata_llm_failure_facts.item_key IS
    'The item within the run; count distinct (run_id, item_key) for failed items rather than calls.';
COMMENT ON COLUMN gata_llm_failure_facts.kind IS
    'TRUNCATED, INVALID_JSON, NO_USABLE_ANSWER, REJECTED, or TIMED_OUT.';
COMMENT ON COLUMN gata_llm_failure_facts.completion_tokens IS
    'Tokens the server reported for the failed call; NULL when nothing came back.';

-- ---------------------------------------------------------------------------
-- Learning sessions
-- ---------------------------------------------------------------------------

-- A sample's state follows the same rule as LearningSessionRepository.samples, which the session API
-- returns: EXCLUDED with a reason; FAILED when its run is gone or failed before parsing finished;
-- PARSED once a parsing step is done (the run waits at the hold point or has gone further); WAITING
-- otherwise. The parsing steps are found by code, so no step id is written here.
CREATE VIEW v_gata_learning_sessions AS
WITH parsing AS (
    SELECT array_agg(id) AS steps, max(id) AS last_step
    FROM gata_ingestion_steps
    WHERE code IN ('parse_mineru', 'parse_authored')
)
SELECT ls.id                                                    AS session_id,
       c.id                                                     AS customer_id,
       c.name                                                   AS customer,
       p.id                                                     AS project_id,
       p.name                                                   AS project,
       ls.kind,
       ls.status,
       ls.status IN ('COLLECTING', 'ANALYZING', 'PROPOSED')     AS is_open,
       ls.method,
       count(x.document_id)                                     AS samples,
       count(*) FILTER (WHERE x.state = 'WAITING')              AS waiting,
       count(*) FILTER (WHERE x.state = 'PARSED')               AS parsed,
       count(*) FILTER (WHERE x.state = 'FAILED')               AS failed,
       count(*) FILTER (WHERE x.state = 'EXCLUDED')             AS excluded,
       ls.error,
       ls.created,
       ls.analyzed_at,
       ls.closed_at
FROM gata_learning_sessions ls
JOIN gata_projects p ON p.id = ls.project_id
JOIN gata_customers c ON c.id = p.customer_id
CROSS JOIN parsing
LEFT JOIN LATERAL (
    SELECT s.document_id,
           CASE
               WHEN s.excluded_reason IS NOT NULL THEN 'EXCLUDED'
               WHEN r.id IS NULL THEN 'FAILED'
               WHEN r.current_step > parsing.last_step
                    OR (r.current_step = ANY (parsing.steps) AND r.step_status = 'DONE') THEN 'PARSED'
               WHEN r.step_status = 'FAILED' THEN 'FAILED'
               ELSE 'WAITING'
           END AS state
    FROM gata_learning_samples s
    LEFT JOIN gata_ingestion_runs r ON r.id = s.run_id
    WHERE s.session_id = ls.id
) x ON true
WHERE c.deleted_at IS NULL
  AND p.deleted_at IS NULL
GROUP BY ls.id, c.id, c.name, p.id, p.name, ls.kind, ls.status, ls.method, ls.error, ls.created, ls.analyzed_at,
         ls.closed_at;

COMMENT ON VIEW v_gata_learning_sessions IS
    'One row per learning session of a live customer and project, with how many of its samples are waiting for parsing, parsed, failed, or excluded. Read open sessions with WHERE is_open.';
COMMENT ON COLUMN v_gata_learning_sessions.is_open IS
    'True while the session owns the project''s hold point (COLLECTING, ANALYZING, PROPOSED): the project is in LEARNING mode.';
COMMENT ON COLUMN v_gata_learning_sessions.samples IS
    'Documents in the session, excluded ones included.';
COMMENT ON COLUMN v_gata_learning_sessions.waiting IS
    'Samples whose run has not finished parsing.';
COMMENT ON COLUMN v_gata_learning_sessions.parsed IS
    'Samples whose parsing step is done; these can be analyzed.';
COMMENT ON COLUMN v_gata_learning_sessions.failed IS
    'Samples whose run failed before parsing finished, or whose run was deleted.';
COMMENT ON COLUMN v_gata_learning_sessions.excluded IS
    'Samples left out of analysis: images, documents without structure, parse failures found by analysis, and those excluded by a person.';
