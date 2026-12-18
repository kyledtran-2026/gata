-- GATA schema 4/10: extraction and question profiles, and a project's ingestion settings: hold
-- point, question profile, candidate extraction profiles, and question counts.

-- ---------------------------------------------------------------------------
-- Profiles
-- ---------------------------------------------------------------------------

CREATE TABLE gata_extraction_profiles (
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

CREATE TABLE gata_question_profiles (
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
    'Question profiles: the audience whose questions step 600 writes for each chunk (who asks, what they look up, how they word it), in YAML. Rows are never changed; an edit is a new version.';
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
-- Project settings
-- ---------------------------------------------------------------------------

CREATE TABLE gata_project_ingestion_settings (
    project_id          UUID PRIMARY KEY
                        REFERENCES gata_projects (id) ON DELETE CASCADE,
    hold_after_step     INTEGER
                        REFERENCES gata_ingestion_steps (id),
    question_profile_id UUID,
    created             TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated             TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_project_ingestion_settings_question_profile_fk
        FOREIGN KEY (question_profile_id) REFERENCES gata_question_profiles (id),
    CONSTRAINT gata_project_ingestion_settings_hold_ck CHECK (hold_after_step > gata_first_step() AND hold_after_step < gata_last_step())
);

CREATE TRIGGER gata_project_ingestion_settings_updated
    BEFORE UPDATE ON gata_project_ingestion_settings
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_project_ingestion_settings IS
    'Ingestion settings of a project. A project without a row has no hold and uses the default question profile. Candidate extraction profiles are in gata_project_extraction_profiles, question counts in gata_project_question_settings.';
COMMENT ON COLUMN gata_project_ingestion_settings.project_id IS
    'Project the settings belong to.';
COMMENT ON COLUMN gata_project_ingestion_settings.hold_after_step IS
    'New runs stop after this step until released, for example 200 to parse sample documents and choose a profile before extraction. NULL: runs do not stop.';
COMMENT ON COLUMN gata_project_ingestion_settings.question_profile_id IS
    'Question profile version step 600 writes the project''s questions with. A version, not a name, so editing the profile does not change the project until the new version is selected. NULL: the built-in profile named by gata.questions.default-profile.';
COMMENT ON COLUMN gata_project_ingestion_settings.created IS
    'When the row was created.';
COMMENT ON COLUMN gata_project_ingestion_settings.updated IS
    'When the row was last updated (maintained by trigger).';

CREATE TABLE gata_project_extraction_profiles (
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

CREATE TABLE gata_project_question_settings (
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

CREATE TRIGGER gata_project_question_settings_updated
    BEFORE UPDATE ON gata_project_question_settings
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_project_question_settings IS
    'A project''s question settings for step 600: the layer between a document family''s own settings (the questions section of its extraction profile) and the built-in defaults. Each value is taken from the family when it sets it, else from here, else the default. A null column or a kind missing from per_kind is not set. No row: the project sets nothing.';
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
