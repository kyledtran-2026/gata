-- GATA application configuration: runtime-editable settings grouped by type.
-- Idempotent: can be run again without errors or duplicates.

CREATE TABLE IF NOT EXISTS gata_app_config_type (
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

CREATE TABLE IF NOT EXISTS gata_app_config (
    config_type VARCHAR(64) PRIMARY KEY
                REFERENCES gata_app_config_type (id) ON DELETE CASCADE,
    parameters  JSONB NOT NULL DEFAULT '{}'::jsonb,
    version     BIGINT NOT NULL DEFAULT 0,
    created     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_app_config_parameters_ck CHECK (jsonb_typeof(parameters) = 'object')
);

CREATE OR REPLACE TRIGGER gata_app_config_updated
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

INSERT INTO gata_app_config_type (id, description) VALUES
    ('APP', 'Application settings')
ON CONFLICT (id) DO UPDATE
    SET description = EXCLUDED.description;
