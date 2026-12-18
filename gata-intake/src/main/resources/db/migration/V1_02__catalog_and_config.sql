-- GATA schema 2/10: document types, the pipeline step catalog and step lists, and application
-- configuration. Their rows are in V1_10__seed_data.

-- ---------------------------------------------------------------------------
-- Document types and pipeline steps
-- ---------------------------------------------------------------------------

CREATE TABLE gata_doctypes (
    id            VARCHAR(12) PRIMARY KEY,
    description   VARCHAR(200),
    content_types VARCHAR(255)[] NOT NULL DEFAULT '{}',
    CONSTRAINT gata_doctypes_id_lower_ck CHECK (id = lower(id))
);

COMMENT ON TABLE gata_doctypes IS
    'Supported document types, keyed by lowercase file extension.';
COMMENT ON COLUMN gata_doctypes.id IS
    'Lowercase file extension without the dot, for example pdf.';
COMMENT ON COLUMN gata_doctypes.description IS
    'Human-readable name of the document type.';
COMMENT ON COLUMN gata_doctypes.content_types IS
    'Content types (as detected by Apache Tika) accepted for this extension. An upload whose detected type is not listed is rejected.';

CREATE TABLE gata_ingestion_steps (
    id          INTEGER PRIMARY KEY,
    code        VARCHAR(40) NOT NULL,
    description TEXT,
    CONSTRAINT gata_ingestion_steps_code_uk UNIQUE (code)
);

COMMENT ON TABLE gata_ingestion_steps IS
    'Catalog of pipeline steps. The hundreds digit of an id is its phase (100 intake, 200 parsing, 300 enrichment before chunking, 400 chunking, 500 and 600 enrichment after chunking, 700 indexing, 1000 completed), and ids leave gaps so a step can go between two others or start a new phase.';
COMMENT ON COLUMN gata_ingestion_steps.id IS
    'Step id. Step lists are ordered by id; gata_first_step() (100, upload) is always first and gata_last_step() (1000, completed) always last.';
COMMENT ON COLUMN gata_ingestion_steps.code IS
    'Stable code used in code and logs, for example parse_mineru.';
COMMENT ON COLUMN gata_ingestion_steps.description IS
    'What the step does.';

CREATE TABLE gata_map_ingestion_steps (
    ext            VARCHAR(12) PRIMARY KEY
                   REFERENCES gata_doctypes (id) ON DELETE CASCADE,
    steps          INTEGER[] NOT NULL,
    optional_steps INTEGER[] NOT NULL DEFAULT '{}',
    CONSTRAINT gata_map_ingestion_steps_shape_ck CHECK (
        cardinality(steps) >= 2
        AND steps[1] = gata_first_step()
        AND steps[cardinality(steps)] = gata_last_step()
        AND gata_is_ascending(steps)),
    CONSTRAINT gata_map_ingestion_steps_optional_ck
        CHECK (optional_steps <@ steps AND NOT (optional_steps && ARRAY[gata_first_step(), gata_last_step()]))
);

COMMENT ON TABLE gata_map_ingestion_steps IS
    'Ordered list of pipeline steps for each document type. New runs copy this list, and a refreshed run (POST /runs/{id}/refresh) copies it again; other runs keep the list they copied.';
COMMENT ON COLUMN gata_map_ingestion_steps.ext IS
    'Document type (file extension).';
COMMENT ON COLUMN gata_map_ingestion_steps.steps IS
    'Step ids in execution order. Must start with gata_first_step(), end with gata_last_step(), and be ascending. Each id must exist in gata_ingestion_steps (checked by IngestionService, since array elements cannot have a foreign key).';
COMMENT ON COLUMN gata_map_ingestion_steps.optional_steps IS
    'Which of the steps may be skipped. When one of them fails because of the document (StepResult.Fail, for example a model or service that is not configured), the worker records it as SKIPPED in gata_run_step_results and the run goes on; a server problem (Retry) still fails the run once its attempts run out. Never the first or last step. Copied to each run together with steps.';

-- ---------------------------------------------------------------------------
-- Application configuration
-- ---------------------------------------------------------------------------

CREATE TABLE gata_app_config_type (
    id          VARCHAR(64) PRIMARY KEY,
    description VARCHAR(2000),
    CONSTRAINT gata_app_config_type_id_ck CHECK (id ~ '^[A-Z][A-Z0-9_]*$')
);

COMMENT ON TABLE gata_app_config_type IS
    'Configuration groups. Each id matches a constant of the Java enum AppConfigType.';
COMMENT ON COLUMN gata_app_config_type.id IS
    'Enum constant name, for example APP. Stored as text so reordering the enum cannot change meaning.';
COMMENT ON COLUMN gata_app_config_type.description IS
    'What the group configures.';

CREATE TABLE gata_app_config (
    config_type VARCHAR(64) PRIMARY KEY
                REFERENCES gata_app_config_type (id) ON DELETE CASCADE,
    parameters  JSONB NOT NULL DEFAULT '{}'::jsonb,
    version     BIGINT NOT NULL DEFAULT 0,
    created     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_app_config_parameters_ck CHECK (jsonb_typeof(parameters) = 'object')
);

CREATE TRIGGER gata_app_config_updated
    BEFORE UPDATE ON gata_app_config
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_app_config IS
    'Runtime-editable settings, one row per configuration group.';
COMMENT ON COLUMN gata_app_config.config_type IS
    'Configuration group (gata_app_config_type.id).';
COMMENT ON COLUMN gata_app_config.parameters IS
    'Settings as a JSON object of key/value pairs.';
COMMENT ON COLUMN gata_app_config.version IS
    'Optimistic-lock version (JPA @Version). An update based on a stale read fails instead of overwriting newer changes.';
COMMENT ON COLUMN gata_app_config.created IS
    'When the row was created.';
COMMENT ON COLUMN gata_app_config.updated IS
    'When the row was last updated (maintained by trigger).';
