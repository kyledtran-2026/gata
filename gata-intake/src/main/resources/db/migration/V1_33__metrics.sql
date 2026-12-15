-- GATA metrics: how each step attempt ended, error signatures for grouping failures, and the fact
-- views behind /api/v1/metrics (overview, throughput, tenants, steps, failures, slowest runs,
-- model calls).
-- Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- How each attempt ended
-- ---------------------------------------------------------------------------

-- status says only DONE or FAILED. A failure that was retried and recovered, one that stopped the
-- run, and a worker shutdown all read FAILED there, so failure counts would mix noise from restarts
-- with problems that need a person. outcome keeps them apart.
ALTER TABLE gata_ingestion_step_log ADD COLUMN IF NOT EXISTS outcome VARCHAR(12);

-- Existing rows: what the error text and the run's state tell. Only rows without an outcome are
-- touched, so a second run of the migration changes nothing.
UPDATE gata_ingestion_step_log
SET outcome = CASE
                  WHEN status = 'DONE' THEN 'DONE'
                  WHEN error IN ('lease expired', 'lease lost to another worker') THEN 'LEASE_LOST'
                  WHEN error = 'interrupted (shutdown)' THEN 'INTERRUPTED'
                  ELSE 'RETRY'
              END
WHERE outcome IS NULL
  AND status <> 'RUNNING';

-- The newest failed attempt at the step a FAILED run stopped on is the one that stopped it.
UPDATE gata_ingestion_step_log l
SET outcome = CASE WHEN r.error LIKE 'Gave up after %' THEN 'GAVE_UP' ELSE 'FAIL' END
FROM gata_ingestion_runs r
WHERE r.id = l.run_id
  AND r.step_status = 'FAILED'
  AND l.outcome = 'RETRY'
  AND l.id = (SELECT x.id
              FROM gata_ingestion_step_log x
              WHERE x.run_id = r.id AND x.step = r.current_step AND x.status = 'FAILED'
              ORDER BY x.started_at DESC, x.id DESC
              LIMIT 1);

DO $do$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'gata_ingestion_step_log_outcome_ck') THEN
        ALTER TABLE gata_ingestion_step_log
            ADD CONSTRAINT gata_ingestion_step_log_outcome_ck
                CHECK ((outcome IS NULL OR outcome IN ('DONE', 'RETRY', 'GAVE_UP', 'FAIL', 'LEASE_LOST', 'INTERRUPTED'))
                       AND (status = 'RUNNING') = (outcome IS NULL)
                       AND (status = 'DONE') = (outcome IS NOT DISTINCT FROM 'DONE'));
    END IF;
END;
$do$;

COMMENT ON COLUMN gata_ingestion_step_log.outcome IS
    'How the attempt ended: DONE; RETRY (temporary problem, the step runs again); GAVE_UP (temporary problem at the last allowed attempt, so the run FAILED); FAIL (permanent problem, the run FAILED); LEASE_LOST (the worker stopped heartbeating or another worker took the run); INTERRUPTED (shutdown; the run was given back). NULL while RUNNING. LEASE_LOST and INTERRUPTED are infrastructure, not problems of the document.';

-- Range scans of the metrics endpoints: attempts by start, runs by creation.
CREATE INDEX IF NOT EXISTS gata_ingestion_step_log_started_ix
    ON gata_ingestion_step_log (started_at);
CREATE INDEX IF NOT EXISTS gata_ingestion_runs_created_ix
    ON gata_ingestion_runs (created);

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
CREATE OR REPLACE FUNCTION gata_error_signature(message TEXT) RETURNS TEXT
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
-- Fact views
-- ---------------------------------------------------------------------------

-- One row per run with its tenant, outcome, times, and size. A FAILED run ends when it was marked
-- failed (its updated time; nothing touches a failed run until it is retriggered), so its wall
-- clock does not keep growing as gata_run_times' does.
CREATE OR REPLACE VIEW gata_run_facts AS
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
       k.pages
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
WHERE c.deleted_at IS NULL
  AND p.deleted_at IS NULL;

COMMENT ON VIEW gata_run_facts IS
    'One row per run of a live customer and project, for metrics: tenant, document, outcome, times, attempts, chunks, and pages. Filter by created for runs started in a period, by ended_at for runs finished in it.';
COMMENT ON COLUMN gata_run_facts.outcome IS
    'COMPLETED, FAILED (stopped until retriggered), or OPEN (running, queued, waiting for a retry, or held).';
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
    'Pages, from the last page any chunk covers; NULL before step 30 has written chunks.';

-- One row per step attempt with its tenant and error signature.
CREATE OR REPLACE VIEW gata_attempt_facts AS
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
       l.outcome IN ('LEASE_LOST', 'INTERRUPTED')       AS infrastructure,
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
    'True when the attempt ended because of the worker, not the document (LEASE_LOST, INTERRUPTED).';
COMMENT ON COLUMN gata_attempt_facts.duration IS
    'Time of the attempt; a running attempt counts up to now.';
COMMENT ON COLUMN gata_attempt_facts.error_signature IS
    'gata_error_signature(error): the error with its variable parts replaced, for grouping.';

-- One row per item a model step worked on: images (25), table pages read again (26), tables (27),
-- context lines (50), and question sets (60). Each table keeps only its latest result per item, so
-- a FAILED row is an item that is still failed, not every failure there ever was.
CREATE OR REPLACE VIEW gata_item_facts AS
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
FROM (SELECT ingestion_run_id AS run_id, 25 AS step, 'IMAGE' AS item_kind,
             CASE status WHEN 'DESCRIBED' THEN 'DONE' ELSE status END AS status,
             model, duration_ms IS NOT NULL AS model_call, duration_ms, output_tokens, error, updated AS at
      FROM gata_images
      UNION ALL
      SELECT ingestion_run_id, 26, 'TABLE_PAGE',
             CASE status WHEN 'READ' THEN 'DONE' ELSE status END,
             model, duration_ms IS NOT NULL, duration_ms, output_tokens, error, updated
      FROM gata_table_extractions
      UNION ALL
      SELECT ingestion_run_id, 27, 'TABLE',
             CASE description_status WHEN 'DESCRIBED' THEN 'DONE' ELSE description_status END,
             model, duration_ms IS NOT NULL, duration_ms, output_tokens, error, updated
      FROM gata_tables
      WHERE description_status <> 'PENDING'
      UNION ALL
      SELECT ingestion_run_id, 50, 'CHUNK_CONTEXT', status,
             model, reused_from IS NULL, CASE WHEN reused_from IS NULL THEN duration_ms END, output_tokens, error,
             created
      FROM gata_chunk_contexts
      UNION ALL
      SELECT ingestion_run_id, 60, 'QUESTION_SET', status,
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
    'One row per item a model step worked on (IMAGE 25, TABLE_PAGE 26, TABLE 27, CHUNK_CONTEXT 50, QUESTION_SET 60) with its status, model time, and error signature. Only the latest result of each item is kept, so FAILED rows are items still failed. Filter by at for a period.';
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
