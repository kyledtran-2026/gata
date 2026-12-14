-- GATA refresh: what wrote each description, and refreshing a run's model results on request.
-- Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- Provenance of descriptions
-- ---------------------------------------------------------------------------

-- model (already stored) names the model; prompt_version fingerprints what it was asked;
-- app_version is the build that asked; described_at is when, kept apart from "updated", which
-- every rewrite of the row's other columns moves.
ALTER TABLE gata_images ADD COLUMN IF NOT EXISTS prompt_version VARCHAR(20);
ALTER TABLE gata_images ADD COLUMN IF NOT EXISTS app_version VARCHAR(60);
ALTER TABLE gata_images ADD COLUMN IF NOT EXISTS described_at TIMESTAMPTZ;

COMMENT ON COLUMN gata_images.prompt_version IS
    'Fingerprint of the prompts and response schema the description was written with (ImageDescriber.PROMPT_VERSION). NULL when not described.';
COMMENT ON COLUMN gata_images.app_version IS
    'GATA build version that wrote the description, from GET /api/v1/version. NULL when not described.';
COMMENT ON COLUMN gata_images.described_at IS
    'When the description was written. NULL when not described.';

ALTER TABLE gata_tables ADD COLUMN IF NOT EXISTS prompt_version VARCHAR(20);
ALTER TABLE gata_tables ADD COLUMN IF NOT EXISTS app_version VARCHAR(60);
ALTER TABLE gata_tables ADD COLUMN IF NOT EXISTS described_at TIMESTAMPTZ;

COMMENT ON COLUMN gata_tables.prompt_version IS
    'Fingerprint of the prompts and response schema the description was written with (TableDescriber.PROMPT_VERSION). NULL when not described.';
COMMENT ON COLUMN gata_tables.app_version IS
    'GATA build version that wrote the description, from GET /api/v1/version. NULL when not described.';
COMMENT ON COLUMN gata_tables.described_at IS
    'When the description was written. NULL when not described.';

-- ---------------------------------------------------------------------------
-- Run refresh
-- ---------------------------------------------------------------------------

ALTER TABLE gata_ingestion_runs ADD COLUMN IF NOT EXISTS refresh_mode VARCHAR(10);
ALTER TABLE gata_ingestion_runs ADD COLUMN IF NOT EXISTS refresh_requested_at TIMESTAMPTZ;

DO $do$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'gata_ingestion_runs_refresh_ck') THEN
        ALTER TABLE gata_ingestion_runs
            ADD CONSTRAINT gata_ingestion_runs_refresh_ck
                CHECK ((refresh_mode IS NULL) = (refresh_requested_at IS NULL)
                       AND (refresh_mode IS NULL OR refresh_mode IN ('STALE', 'ALL')));
    END IF;
END;
$do$;

COMMENT ON COLUMN gata_ingestion_runs.refresh_mode IS
    'Last refresh requested through POST /runs/{id}/refresh: STALE (steps 25 and 27 redo descriptions whose model or prompt version differs from the current ones) or ALL (they redo every description written before refresh_requested_at). NULL: never refreshed; steps keep every stored description.';
COMMENT ON COLUMN gata_ingestion_runs.refresh_requested_at IS
    'When the last refresh was requested. Descriptions written after it count as fresh, so a retried step does not redo them.';
