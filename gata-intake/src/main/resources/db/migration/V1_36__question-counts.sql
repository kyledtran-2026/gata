-- GATA question counts per chunk kind: the project layer of the question settings, and the
-- resolved settings each run records.
-- Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- Project question settings
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_project_question_settings (
    project_id UUID PRIMARY KEY
               REFERENCES gata_projects (id) ON DELETE CASCADE,
    per_chunk  SMALLINT,
    per_kind   JSONB NOT NULL DEFAULT '{}'::jsonb,
    kinds      TEXT[],
    min_tokens INTEGER,
    created    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_project_question_settings_per_chunk_ck CHECK (per_chunk IS NULL OR per_chunk BETWEEN 0 AND 20),
    CONSTRAINT gata_project_question_settings_per_kind_ck CHECK (jsonb_typeof(per_kind) = 'object'),
    CONSTRAINT gata_project_question_settings_kinds_ck CHECK (
        kinds IS NULL
        OR (cardinality(kinds) > 0
            AND kinds <@ ARRAY['TEXT', 'TABLE_DESCRIPTION', 'TABLE_ROWS', 'DRAWING', 'FIGURE']::text[])),
    CONSTRAINT gata_project_question_settings_min_tokens_ck CHECK (min_tokens IS NULL OR min_tokens BETWEEN 0 AND 8192)
);

CREATE OR REPLACE TRIGGER gata_project_question_settings_updated
    BEFORE UPDATE ON gata_project_question_settings
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_project_question_settings IS
    'A project''s question settings for step 60: the layer between a document family''s own settings (the questions section of its extraction profile) and the built-in defaults. Each value is taken from the family when it sets it, else from here, else the default. A null column or a kind missing from per_kind is not set. No row: the project sets nothing.';
COMMENT ON COLUMN gata_project_question_settings.project_id IS
    'Project the settings belong to. Deleting the project deletes them.';
COMMENT ON COLUMN gata_project_question_settings.per_chunk IS
    'Questions for a chunk of a selected kind without a count of its own, 0 to 20; 0 turns questions off. NULL: not set.';
COMMENT ON COLUMN gata_project_question_settings.per_kind IS
    'Counts for single chunk kinds, overriding per_chunk, as a JSON object such as {"FIGURE": 5, "TABLE_DESCRIPTION": 4}; 0 gives a kind none. Kinds not listed are not set.';
COMMENT ON COLUMN gata_project_question_settings.kinds IS
    'Chunk kinds that get questions (TEXT, TABLE_DESCRIPTION, TABLE_ROWS, DRAWING, FIGURE); never empty. NULL: not set.';
COMMENT ON COLUMN gata_project_question_settings.min_tokens IS
    'Chunks whose text (header excluded) has fewer tokens get no questions. NULL: not set.';
COMMENT ON COLUMN gata_project_question_settings.created IS
    'When the project first had settings.';
COMMENT ON COLUMN gata_project_question_settings.updated IS
    'When the settings last changed.';

-- ---------------------------------------------------------------------------
-- Settings recorded on the run
-- ---------------------------------------------------------------------------

ALTER TABLE gata_ingestion_runs ADD COLUMN IF NOT EXISTS question_settings JSONB;

ALTER TABLE gata_ingestion_runs DROP CONSTRAINT IF EXISTS gata_ingestion_runs_question_settings_ck;
ALTER TABLE gata_ingestion_runs
    ADD CONSTRAINT gata_ingestion_runs_question_settings_ck
        CHECK (question_settings IS NULL OR jsonb_typeof(question_settings) = 'object');

COMMENT ON COLUMN gata_ingestion_runs.question_settings IS
    'Question settings step 60 resolved for the run (perChunk, perKind, kinds, minTokens), recorded on its first execution and kept through retries and FAILED refreshes so the counts do not change under a run; a STALE or ALL refresh resolves them again. NULL before step 60 has run.';
