-- The catalog: which projects and releases are loaded, and which release each project searches.
-- The content of a release is not here. Every loaded release has a schema of its own, created by the
-- store from db/release/, so a search reads only its release's rows and indexes, switching is an
-- update of one row here, and removing a release is DROP SCHEMA.
-- Idempotent: can be run again without errors.

CREATE SCHEMA IF NOT EXISTS catalog;

COMMENT ON SCHEMA catalog IS
    'GATA-CHAT''s own tables, managed by Flyway. Loaded releases are in one rel_* schema each, managed by the release store.';

CREATE TABLE IF NOT EXISTS catalog.projects (
    id                  UUID PRIMARY KEY,
    name                TEXT NOT NULL,
    active_release_id   UUID,
    previous_release_id UUID,
    created             TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated             TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT projects_previous_ck CHECK (previous_release_id <> active_release_id)
);

COMMENT ON TABLE catalog.projects IS
    'Projects that have had a release loaded. The project is the access boundary.';
COMMENT ON COLUMN catalog.projects.id IS 'Project id as GATA-Intake assigned it.';
COMMENT ON COLUMN catalog.projects.name IS 'Project name in the active release, or in the first loaded release before the first switch.';
COMMENT ON COLUMN catalog.projects.active_release_id IS
    'The release searches use. Changing it is the switch. NULL until a release is activated.';
COMMENT ON COLUMN catalog.projects.previous_release_id IS
    'The release a rollback returns to: the one active before the last switch. NULL after a rollback, or when that release was removed.';
COMMENT ON COLUMN catalog.projects.created IS 'When the first release of the project was loaded.';
COMMENT ON COLUMN catalog.projects.updated IS 'When the active release last changed.';

CREATE TABLE IF NOT EXISTS catalog.releases (
    id             UUID PRIMARY KEY,
    project_id     UUID NOT NULL REFERENCES catalog.projects (id),
    sequence       INTEGER NOT NULL,
    schema_name    TEXT NOT NULL,
    layout_version INTEGER NOT NULL,
    manifest       JSONB NOT NULL,
    project        JSONB NOT NULL,
    loaded_at      TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT releases_sequence_uk UNIQUE (project_id, sequence),
    CONSTRAINT releases_schema_uk UNIQUE (schema_name),
    CONSTRAINT releases_project_uk UNIQUE (project_id, id),
    CONSTRAINT releases_sequence_ck CHECK (sequence > 0),
    CONSTRAINT releases_schema_ck CHECK (schema_name ~ '^rel_[a-z0-9_]{1,59}$')
);

COMMENT ON TABLE catalog.releases IS
    'Completely loaded releases. A row is committed together with its schema, so a failed load leaves neither.';
COMMENT ON COLUMN catalog.releases.id IS 'Release id from the manifest.';
COMMENT ON COLUMN catalog.releases.project_id IS 'The released project.';
COMMENT ON COLUMN catalog.releases.sequence IS 'Release number within the project.';
COMMENT ON COLUMN catalog.releases.schema_name IS
    'Schema with the release''s tables. Goes into SQL as an identifier, so its form is checked here and in Java.';
COMMENT ON COLUMN catalog.releases.layout_version IS
    'Version of the table template the schema was created from. A release of another layout than the application''s has to be loaded again.';
COMMENT ON COLUMN catalog.releases.manifest IS
    'manifest.json without its files list: embedding space, counts, evaluation baseline, rating scale.';
COMMENT ON COLUMN catalog.releases.project IS
    'data/project.json: the query instruction and question count this release was built with.';
COMMENT ON COLUMN catalog.releases.loaded_at IS 'When the load started writing.';

-- A project can only point to its own releases. Removing the previous release clears the pointer;
-- removing the active one is refused.
ALTER TABLE catalog.projects DROP CONSTRAINT IF EXISTS projects_active_fk;
ALTER TABLE catalog.projects ADD CONSTRAINT projects_active_fk
    FOREIGN KEY (id, active_release_id) REFERENCES catalog.releases (project_id, id);
ALTER TABLE catalog.projects DROP CONSTRAINT IF EXISTS projects_previous_fk;
ALTER TABLE catalog.projects ADD CONSTRAINT projects_previous_fk
    FOREIGN KEY (id, previous_release_id) REFERENCES catalog.releases (project_id, id)
    ON DELETE SET NULL (previous_release_id);
