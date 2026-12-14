-- GATA: headings over table columns, the cost of failed model answers, and refreshing only failed
-- descriptions.
-- Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- Headings over table columns
-- ---------------------------------------------------------------------------

ALTER TABLE gata_tables ADD COLUMN IF NOT EXISTS titles JSONB NOT NULL DEFAULT '[]'::jsonb;

DO $do$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'gata_tables_titles_ck') THEN
        ALTER TABLE gata_tables
            ADD CONSTRAINT gata_tables_titles_ck CHECK (jsonb_typeof(titles) = 'array');
    END IF;
END;
$do$;

COMMENT ON COLUMN gata_tables.titles IS
    'Header rows that title the table instead of naming columns, one text each (JSON array of strings): a row spanning the whole width ("Load (pounds)") or a first row identifying the subject ("Rack 0 Slot 5 1756-ENBT ..."). Shown with the columns in descriptions and row chunks.';
COMMENT ON COLUMN gata_tables.columns IS
    'One name per column, from the header rows that name columns, with the extraction profile''s column names applied and repeated names numbered ("USED ON CODE (2)") (JSON array of strings).';
COMMENT ON COLUMN gata_tables.header_rows IS
    'Header rows as printed on the first page, title rows included (JSON array of arrays of strings).';
COMMENT ON COLUMN gata_tables.content_sha256 IS
    'SHA-256 of what the description is written from (caption, section path, titles, columns, rows). A run of step 27 keeps a description whose content is unchanged.';

-- ---------------------------------------------------------------------------
-- Cost of failed model answers
-- ---------------------------------------------------------------------------

ALTER TABLE gata_images ADD COLUMN IF NOT EXISTS output_tokens INTEGER;
ALTER TABLE gata_tables ADD COLUMN IF NOT EXISTS output_tokens INTEGER;

COMMENT ON COLUMN gata_images.output_tokens IS
    'For a FAILED image: tokens the model generated in its last call, as the server reported them; equal to the max-tokens setting when the answer was cut off. NULL otherwise.';
COMMENT ON COLUMN gata_tables.output_tokens IS
    'For a FAILED table: tokens the model generated in its last call, as the server reported them; equal to the max-tokens setting when the answer was cut off. NULL otherwise.';
COMMENT ON COLUMN gata_images.duration_ms IS
    'Time spent in the model calls for the image, a retry after a cut-off included, for a description or a failed answer. NULL when no call was made (skipped, copied, file missing).';
COMMENT ON COLUMN gata_tables.duration_ms IS
    'Time spent in the model calls for the table, a retry after a cut-off included, for a description or a failed answer. NULL when no call was made.';
COMMENT ON COLUMN gata_images.copied_from_index IS
    'Element whose result this row copies: the same image file used again, or a file of the same small icon (matched by fingerprint). NULL for an image described on its own.';

-- ---------------------------------------------------------------------------
-- Refresh mode FAILED
-- ---------------------------------------------------------------------------

ALTER TABLE gata_ingestion_runs DROP CONSTRAINT IF EXISTS gata_ingestion_runs_refresh_ck;
ALTER TABLE gata_ingestion_runs
    ADD CONSTRAINT gata_ingestion_runs_refresh_ck
        CHECK ((refresh_mode IS NULL) = (refresh_requested_at IS NULL)
               AND (refresh_mode IS NULL OR refresh_mode IN ('STALE', 'ALL', 'FAILED')));

COMMENT ON COLUMN gata_ingestion_runs.refresh_mode IS
    'Last refresh requested through POST /runs/{id}/refresh: STALE (steps 25 and 27 redo descriptions whose model or prompt version differs from the current ones), ALL (they redo every description written before refresh_requested_at), or FAILED (they keep every description and redo only failed and missing ones). NULL: never refreshed; steps keep every stored description.';
