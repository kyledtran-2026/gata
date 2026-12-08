-- GATA step progress: item counts on step attempts and the gata_step_progress view.
-- Idempotent: can be run again without errors or duplicates.

-- Steps that call a model once per item (25 images, 27 tables) report how many items the attempt
-- has to process and how many are finished, on the attempt's own log row. Each attempt has its
-- own counts, because a retry only processes what the earlier attempts left.

ALTER TABLE gata_ingestion_step_log ADD COLUMN IF NOT EXISTS progress_total INTEGER;
ALTER TABLE gata_ingestion_step_log ADD COLUMN IF NOT EXISTS progress_done INTEGER NOT NULL DEFAULT 0;
ALTER TABLE gata_ingestion_step_log ADD COLUMN IF NOT EXISTS progress_failed INTEGER NOT NULL DEFAULT 0;
ALTER TABLE gata_ingestion_step_log ADD COLUMN IF NOT EXISTS progress_last_item TEXT;
ALTER TABLE gata_ingestion_step_log ADD COLUMN IF NOT EXISTS progress_updated_at TIMESTAMPTZ;

DO $do$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'gata_ingestion_step_log_progress_ck') THEN
        ALTER TABLE gata_ingestion_step_log
            ADD CONSTRAINT gata_ingestion_step_log_progress_ck
                CHECK (progress_done >= 0 AND progress_failed >= 0 AND progress_failed <= progress_done
                       AND (progress_total IS NULL OR progress_total >= 0));
    END IF;
END;
$do$;

COMMENT ON COLUMN gata_ingestion_step_log.progress_total IS
    'Items this attempt has to process, for example images to describe; NULL for steps that do not report progress.';
COMMENT ON COLUMN gata_ingestion_step_log.progress_done IS
    'Items finished so far in this attempt, failed ones included.';
COMMENT ON COLUMN gata_ingestion_step_log.progress_failed IS
    'Finished items that failed (stored as FAILED and retried by a later attempt).';
COMMENT ON COLUMN gata_ingestion_step_log.progress_last_item IS
    'The item finished last, for example "element 1234, page 217" or "Table 7-83".';
COMMENT ON COLUMN gata_ingestion_step_log.progress_updated_at IS
    'When an item last finished; long silence on a running attempt means a slow or stuck model call.';

-- Running attempts with their progress. The estimate assumes the remaining items take as long as
-- the finished ones did on average, setup time included, so it is rough early in an attempt.
CREATE OR REPLACE VIEW gata_step_progress AS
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
    'Step attempts running now, with item progress for steps that report it (25 image descriptions, 27 table descriptions) and a rough time remaining.';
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
