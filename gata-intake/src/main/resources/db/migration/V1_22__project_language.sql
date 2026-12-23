-- GATA schema change 22: the language of a project's documents, and the language each run works in.
--
--   gata_project_ingestion_settings.language   ProjectLanguage   (catalog: projectLanguage)
--   gata_ingestion_runs.language               ProjectLanguage
--
-- The setting may be NULL, which means English, so projects without a row or a choice need no data
-- change. A run gets its value when it is created or refreshed; runs from before this migration
-- keep NULL and are read as English.
--
-- Columns are added if missing and each constraint is dropped and added again, so the migration can
-- run twice. NULL passes a CHECK.

ALTER TABLE gata_project_ingestion_settings ADD COLUMN IF NOT EXISTS language VARCHAR(5);
ALTER TABLE gata_project_ingestion_settings DROP CONSTRAINT IF EXISTS gata_project_ingestion_settings_language_ck;
ALTER TABLE gata_project_ingestion_settings ADD CONSTRAINT gata_project_ingestion_settings_language_ck
    CHECK (language IN ('en', 'fr', 'es', 'de', 'it', 'pt'));

COMMENT ON COLUMN gata_project_ingestion_settings.language IS
    'Language of the project''s documents, an ISO 639-1 code: en, fr, es, de, it, or pt. New runs copy it. NULL: English.';

ALTER TABLE gata_ingestion_runs ADD COLUMN IF NOT EXISTS language VARCHAR(5);
ALTER TABLE gata_ingestion_runs DROP CONSTRAINT IF EXISTS gata_ingestion_runs_language_ck;
ALTER TABLE gata_ingestion_runs ADD CONSTRAINT gata_ingestion_runs_language_ck
    CHECK (language IN ('en', 'fr', 'es', 'de', 'it', 'pt'));

COMMENT ON COLUMN gata_ingestion_runs.language IS
    'Copy of the project''s language (en when it has none) taken when the run was created, and again by a refresh from step 400 (chunk) or earlier. A refresh from a later step keeps it, because the run''s chunks stay as they are. NULL: the run is older than this column; read as English.';
