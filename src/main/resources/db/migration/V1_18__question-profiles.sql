-- GATA question profiles: who asks a project's questions and how they word them, for hypothetical
-- question generation (step 60). The project's choice and the version a run used.
-- Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- Question profiles
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_question_profiles (
    id          UUID PRIMARY KEY DEFAULT uuidv7(),
    customer_id UUID
                REFERENCES gata_customers (id) ON DELETE CASCADE,
    name        VARCHAR(64) NOT NULL,
    version     INTEGER NOT NULL,
    description TEXT,
    source      TEXT NOT NULL,
    definition  JSONB NOT NULL,
    sha256      CHAR(64) NOT NULL,
    builtin     BOOLEAN NOT NULL DEFAULT false,
    created     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_question_profiles_version_uk UNIQUE NULLS NOT DISTINCT (customer_id, name, version),
    CONSTRAINT gata_question_profiles_name_ck CHECK (name ~ '^[a-z0-9][a-z0-9._-]*$'),
    CONSTRAINT gata_question_profiles_version_ck CHECK (version > 0),
    CONSTRAINT gata_question_profiles_sha_ck CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT gata_question_profiles_builtin_ck CHECK (NOT builtin OR customer_id IS NULL),
    CONSTRAINT gata_question_profiles_definition_ck CHECK (jsonb_typeof(definition) = 'object')
);

COMMENT ON TABLE gata_question_profiles IS
    'Question profiles: the audience whose questions step 60 writes for each chunk (who asks, what they look up, how they word it), in YAML. Rows are never changed; an edit is a new version.';
COMMENT ON COLUMN gata_question_profiles.id IS
    'Profile version id (UUIDv7). Projects, runs, and question sets reference a specific version.';
COMMENT ON COLUMN gata_question_profiles.customer_id IS
    'Customer that owns the profile; NULL for built-in profiles.';
COMMENT ON COLUMN gata_question_profiles.name IS
    'Profile name from the YAML, unique per owner together with the version.';
COMMENT ON COLUMN gata_question_profiles.version IS
    'Version number per owner and name, starting at 1. Saving changed YAML under an existing name adds the next version.';
COMMENT ON COLUMN gata_question_profiles.description IS
    'Description from the YAML: which collections the profile is for.';
COMMENT ON COLUMN gata_question_profiles.source IS
    'The YAML exactly as submitted, comments included. The source of truth; definition is derived from it.';
COMMENT ON COLUMN gata_question_profiles.definition IS
    'The parsed YAML as JSON, for queries. Written when the row is created.';
COMMENT ON COLUMN gata_question_profiles.sha256 IS
    'SHA-256 of source. Saving the same YAML again returns the existing version instead of adding one.';
COMMENT ON COLUMN gata_question_profiles.builtin IS
    'True for profiles shipped with GATA (classpath question-profiles/*.yaml), loaded at startup.';
COMMENT ON COLUMN gata_question_profiles.created IS
    'When the version was saved.';

-- ---------------------------------------------------------------------------
-- The project's choice and the version a run used
-- ---------------------------------------------------------------------------

ALTER TABLE gata_project_ingestion_settings ADD COLUMN IF NOT EXISTS question_profile_id UUID;
ALTER TABLE gata_ingestion_runs ADD COLUMN IF NOT EXISTS question_profile_id UUID;

DO $do$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'gata_project_ingestion_settings_question_profile_fk') THEN
        ALTER TABLE gata_project_ingestion_settings
            ADD CONSTRAINT gata_project_ingestion_settings_question_profile_fk
                FOREIGN KEY (question_profile_id) REFERENCES gata_question_profiles (id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'gata_ingestion_runs_question_profile_fk') THEN
        ALTER TABLE gata_ingestion_runs
            ADD CONSTRAINT gata_ingestion_runs_question_profile_fk
                FOREIGN KEY (question_profile_id) REFERENCES gata_question_profiles (id);
    END IF;
END;
$do$;

COMMENT ON COLUMN gata_project_ingestion_settings.question_profile_id IS
    'Question profile version step 60 writes the project''s questions with. A version, not a name, so editing the profile does not change the project until the new version is selected. NULL: the built-in profile named by gata.questions.default-profile.';
COMMENT ON COLUMN gata_ingestion_runs.question_profile_id IS
    'Question profile version step 60 used for this run, recorded when the step starts, so every chunk of the run is written for one audience and the run can be explained after the project''s choice changes.';
