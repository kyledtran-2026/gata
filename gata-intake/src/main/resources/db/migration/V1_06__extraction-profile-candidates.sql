-- GATA extraction profile choice: a project's candidate profiles and a document's own profile.
-- Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- Project candidate profiles
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_project_extraction_profiles (
    project_id UUID NOT NULL
               REFERENCES gata_projects (id) ON DELETE CASCADE,
    profile_id UUID NOT NULL
               REFERENCES gata_extraction_profiles (id),
    created    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_project_extraction_profiles_pk PRIMARY KEY (project_id, profile_id)
);

COMMENT ON TABLE gata_project_extraction_profiles IS
    'Profile versions a project''s documents may be extracted with. One row pins the project to that profile; several let extraction pick the best-scoring of them per document; none lets it pick from every profile visible to the customer.';
COMMENT ON COLUMN gata_project_extraction_profiles.project_id IS
    'Project the candidate belongs to.';
COMMENT ON COLUMN gata_project_extraction_profiles.profile_id IS
    'Candidate profile version: built-in or owned by the project''s customer.';
COMMENT ON COLUMN gata_project_extraction_profiles.created IS
    'When the profile was added to the project''s candidates.';

-- A single project profile from gata_project_ingestion_settings becomes a one-row candidate list.
DO $do$
BEGIN
    IF EXISTS (SELECT 1
               FROM information_schema.columns
               WHERE table_schema = current_schema()
                 AND table_name = 'gata_project_ingestion_settings'
                 AND column_name = 'extraction_profile_id') THEN
        INSERT INTO gata_project_extraction_profiles (project_id, profile_id)
        SELECT project_id, extraction_profile_id
        FROM gata_project_ingestion_settings
        WHERE extraction_profile_id IS NOT NULL
        ON CONFLICT DO NOTHING;
        ALTER TABLE gata_project_ingestion_settings DROP COLUMN extraction_profile_id;
    END IF;
END;
$do$;

COMMENT ON TABLE gata_project_ingestion_settings IS
    'Ingestion settings of a project. A project without a row has no hold. Candidate profiles are in gata_project_extraction_profiles.';

-- ---------------------------------------------------------------------------
-- Document profile
-- ---------------------------------------------------------------------------

ALTER TABLE gata_documents ADD COLUMN IF NOT EXISTS extraction_profile_id UUID;

DO $do$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'gata_documents_profile_fk') THEN
        ALTER TABLE gata_documents
            ADD CONSTRAINT gata_documents_profile_fk
                FOREIGN KEY (extraction_profile_id) REFERENCES gata_extraction_profiles (id);
    END IF;
END;
$do$;

COMMENT ON COLUMN gata_documents.extraction_profile_id IS
    'Profile version chosen for this document, overriding the project''s candidates for its runs that have not yet recorded a profile. Any profile visible to the customer. NULL: the project''s candidates decide.';

COMMENT ON COLUMN gata_ingestion_runs.extraction_profile_id IS
    'Profile version extraction used for this run, recorded when step 30 starts, so the run can be explained and repeated after the document''s or project''s choice changes.';
