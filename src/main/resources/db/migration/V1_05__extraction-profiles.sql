-- GATA extraction profiles, project ingestion settings, and holding runs after a step.
-- Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- Extraction profiles
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_extraction_profiles (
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
    CONSTRAINT gata_extraction_profiles_version_uk UNIQUE NULLS NOT DISTINCT (customer_id, name, version),
    CONSTRAINT gata_extraction_profiles_name_ck CHECK (name ~ '^[a-z0-9][a-z0-9._-]*$'),
    CONSTRAINT gata_extraction_profiles_version_ck CHECK (version > 0),
    CONSTRAINT gata_extraction_profiles_sha_ck CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT gata_extraction_profiles_builtin_ck CHECK (NOT builtin OR customer_id IS NULL),
    CONSTRAINT gata_extraction_profiles_definition_ck CHECK (jsonb_typeof(definition) = 'object')
);

COMMENT ON TABLE gata_extraction_profiles IS
    'Extraction profiles: rules for finding headings and chunking a family of documents, written in YAML. Rows are never changed; an edit is a new version.';
COMMENT ON COLUMN gata_extraction_profiles.id IS
    'Profile version id (UUIDv7). Projects and runs reference a specific version.';
COMMENT ON COLUMN gata_extraction_profiles.customer_id IS
    'Customer that owns the profile; NULL for built-in profiles and profiles shared with every customer.';
COMMENT ON COLUMN gata_extraction_profiles.name IS
    'Profile name from the YAML, unique per owner together with the version.';
COMMENT ON COLUMN gata_extraction_profiles.version IS
    'Version number per owner and name, starting at 1. Saving changed YAML under an existing name adds the next version.';
COMMENT ON COLUMN gata_extraction_profiles.description IS
    'Description from the YAML: which documents the profile is for.';
COMMENT ON COLUMN gata_extraction_profiles.source IS
    'The YAML exactly as submitted, comments included. The source of truth; definition is derived from it.';
COMMENT ON COLUMN gata_extraction_profiles.definition IS
    'The parsed YAML as JSON, for queries. Written when the row is created.';
COMMENT ON COLUMN gata_extraction_profiles.sha256 IS
    'SHA-256 of source. Saving the same YAML again returns the existing version instead of adding one.';
COMMENT ON COLUMN gata_extraction_profiles.builtin IS
    'True for profiles shipped with GATA (classpath extraction-profiles/*.yaml), loaded at startup.';
COMMENT ON COLUMN gata_extraction_profiles.created IS
    'When the version was saved.';

-- ---------------------------------------------------------------------------
-- Project ingestion settings
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_project_ingestion_settings (
    project_id            UUID PRIMARY KEY
                          REFERENCES gata_projects (id) ON DELETE CASCADE,
    hold_after_step       INTEGER
                          REFERENCES gata_ingestion_steps (id),
    extraction_profile_id UUID
                          REFERENCES gata_extraction_profiles (id),
    created               TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated               TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_project_ingestion_settings_hold_ck CHECK (hold_after_step > 10 AND hold_after_step < 100)
);

CREATE OR REPLACE TRIGGER gata_project_ingestion_settings_updated
    BEFORE UPDATE ON gata_project_ingestion_settings
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_project_ingestion_settings IS
    'Ingestion settings of a project. A project without a row has the defaults: no hold, profile chosen per document.';
COMMENT ON COLUMN gata_project_ingestion_settings.project_id IS
    'Project the settings belong to.';
COMMENT ON COLUMN gata_project_ingestion_settings.hold_after_step IS
    'New runs stop after this step until released, for example 20 to parse sample documents and choose a profile before extraction. NULL: runs do not stop.';
COMMENT ON COLUMN gata_project_ingestion_settings.extraction_profile_id IS
    'Profile version used for the project''s documents. NULL: the best-scoring profile is chosen per document.';
COMMENT ON COLUMN gata_project_ingestion_settings.created IS
    'When the row was created.';
COMMENT ON COLUMN gata_project_ingestion_settings.updated IS
    'When the row was last updated (maintained by trigger).';

-- ---------------------------------------------------------------------------
-- Runs: hold point and profile used
-- ---------------------------------------------------------------------------

ALTER TABLE gata_ingestion_runs ADD COLUMN IF NOT EXISTS hold_after_step INTEGER;
ALTER TABLE gata_ingestion_runs ADD COLUMN IF NOT EXISTS extraction_profile_id UUID;

DO $do$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'gata_ingestion_runs_hold_fk') THEN
        ALTER TABLE gata_ingestion_runs
            ADD CONSTRAINT gata_ingestion_runs_hold_fk
                FOREIGN KEY (hold_after_step) REFERENCES gata_ingestion_steps (id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'gata_ingestion_runs_profile_fk') THEN
        ALTER TABLE gata_ingestion_runs
            ADD CONSTRAINT gata_ingestion_runs_profile_fk
                FOREIGN KEY (extraction_profile_id) REFERENCES gata_extraction_profiles (id);
    END IF;
END;
$do$;

COMMENT ON COLUMN gata_ingestion_runs.hold_after_step IS
    'Copy of the project''s hold_after_step taken when the run was created. The worker runs no step after this one until the run is released (set to NULL). NULL: no hold.';
COMMENT ON COLUMN gata_ingestion_runs.extraction_profile_id IS
    'Profile version extraction used for this run, recorded when step 30 starts, so the run can be explained and repeated after the profile changes.';

-- ---------------------------------------------------------------------------
-- Reporting view: hold state and profile
-- ---------------------------------------------------------------------------

CREATE OR REPLACE VIEW v_gata_ingestion_details AS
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
                AND r.current_step <> 100
                AND r.steps[array_position(r.steps, r.current_step) + 1] > r.hold_after_step,
                false)                         AS is_held,
       r.extraction_profile_id
FROM gata_ingestion_runs r
         JOIN gata_document_versions v ON v.id = r.version_id
         JOIN gata_documents d         ON d.id = v.document_id
         JOIN gata_projects p          ON p.id = d.project_id
         JOIN gata_customers c         ON c.id = p.customer_id
         JOIN gata_ingestion_steps s   ON s.id = r.current_step
WHERE c.deleted_at IS NULL
  AND p.deleted_at IS NULL;

COMMENT ON COLUMN v_gata_ingestion_details.hold_after_step IS
    'Step after which the run stops until released; NULL when the run does not stop.';
COMMENT ON COLUMN v_gata_ingestion_details.is_held IS
    'True when the run finished every step up to its hold point and waits to be released.';
COMMENT ON COLUMN v_gata_ingestion_details.extraction_profile_id IS
    'Profile version extraction used for the run, once step 30 has started.';
