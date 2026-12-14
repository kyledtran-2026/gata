-- GATA Phase 1 schema
-- Requires PostgreSQL 18 (uuidv7()) and the pgvector extension package.
-- Idempotent: every statement can be run again against a database that already has the objects.

-- ---------------------------------------------------------------------------
-- Extensions
-- ---------------------------------------------------------------------------

CREATE EXTENSION IF NOT EXISTS vector;     -- embeddings (Phase 2)
CREATE EXTENSION IF NOT EXISTS hstore;     -- key/value columns
CREATE EXTENSION IF NOT EXISTS pg_trgm;    -- fuzzy and partial matching of codes and part numbers
CREATE EXTENSION IF NOT EXISTS unaccent;   -- accent-insensitive search on technical text

-- ---------------------------------------------------------------------------
-- Helpers
-- ---------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION gata_set_updated() RETURNS trigger
LANGUAGE plpgsql AS $fn$
BEGIN
    NEW.updated := now();
RETURN NEW;
END;
$fn$;

COMMENT ON FUNCTION gata_set_updated() IS
    'Trigger function that sets the updated column to now() on every UPDATE.';

CREATE OR REPLACE FUNCTION gata_is_ascending(arr INTEGER[]) RETURNS BOOLEAN
LANGUAGE sql IMMUTABLE AS $fn$
SELECT coalesce(bool_and(arr[i] < arr[i + 1]), true)
FROM generate_series(1, cardinality(arr) - 1) AS i
    $fn$;

COMMENT ON FUNCTION gata_is_ascending(INTEGER[]) IS
    'True when the array is strictly ascending. Used to validate step lists.';

-- ---------------------------------------------------------------------------
-- Lookup tables
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_doctypes (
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

CREATE TABLE IF NOT EXISTS gata_ingestion_steps (
                                                    id          INTEGER PRIMARY KEY,
                                                    code        VARCHAR(40) NOT NULL,
    description TEXT,
    CONSTRAINT gata_ingestion_steps_code_uk UNIQUE (code)
    );

COMMENT ON TABLE gata_ingestion_steps IS
    'Catalog of pipeline steps. Ids are spaced by tens so new steps can be inserted between existing ones.';
COMMENT ON COLUMN gata_ingestion_steps.id IS
    'Step id. Step lists are ordered by id; 10 (upload) is always first and 100 (completed) always last.';
COMMENT ON COLUMN gata_ingestion_steps.code IS
    'Stable code used in code and logs, for example data_parsing.';
COMMENT ON COLUMN gata_ingestion_steps.description IS
    'What the step does.';

CREATE TABLE IF NOT EXISTS gata_map_ingestion_steps (
                                                        ext   VARCHAR(12) PRIMARY KEY
    REFERENCES gata_doctypes (id) ON DELETE CASCADE,
    steps INTEGER[] NOT NULL,
    CONSTRAINT gata_map_ingestion_steps_shape_ck CHECK (
                                                           cardinality(steps) >= 2
    AND steps[1] = 10
    AND steps[cardinality(steps)] = 100
    AND gata_is_ascending(steps)
    )
    );

COMMENT ON TABLE gata_map_ingestion_steps IS
    'Ordered list of pipeline steps for each document type. New runs copy this list; changes do not affect existing runs.';
COMMENT ON COLUMN gata_map_ingestion_steps.ext IS
    'Document type (file extension).';
COMMENT ON COLUMN gata_map_ingestion_steps.steps IS
    'Step ids in execution order. Must start with 10, end with 100, and be ascending. Each id must exist in gata_ingestion_steps (checked by IngestionService, since array elements cannot have a foreign key).';

-- ---------------------------------------------------------------------------
-- Tenants
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_customers (
                                              id          UUID PRIMARY KEY DEFAULT uuidv7(),
    name        VARCHAR(200) NOT NULL,
    object_name VARCHAR(120) NOT NULL,
    description VARCHAR(2000),
    metadata    JSONB NOT NULL DEFAULT '{}'::jsonb,
    created     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated     TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at  TIMESTAMPTZ,
    CONSTRAINT gata_customers_object_name_uk UNIQUE (object_name),
    CONSTRAINT gata_customers_object_name_ck CHECK (object_name ~ '^[a-z0-9][a-z0-9._-]*$')
    );

CREATE UNIQUE INDEX IF NOT EXISTS gata_customers_name_uk
    ON gata_customers (lower(name))
    WHERE deleted_at IS NULL;

CREATE OR REPLACE TRIGGER gata_customers_updated
    BEFORE UPDATE ON gata_customers
                      FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_customers IS
    'Customers (top-level tenants). Soft deleted; the purge job removes them after the retention period.';
COMMENT ON COLUMN gata_customers.id IS
    'Customer id (UUIDv7).';
COMMENT ON COLUMN gata_customers.name IS
    'Display name. Unique (case-insensitive) among customers that are not deleted.';
COMMENT ON COLUMN gata_customers.object_name IS
    'Name used as the first part of object store keys: slug plus the first 8 hex characters of the id. Set on create and never changed.';
COMMENT ON COLUMN gata_customers.description IS
    'Optional description.';
COMMENT ON COLUMN gata_customers.metadata IS
    'Free-form metadata supplied by the API caller.';
COMMENT ON COLUMN gata_customers.created IS
    'When the row was created.';
COMMENT ON COLUMN gata_customers.updated IS
    'When the row was last updated (maintained by trigger).';
COMMENT ON COLUMN gata_customers.deleted_at IS
    'When the customer was soft deleted; NULL if active.';

CREATE TABLE IF NOT EXISTS gata_projects (
                                             id          UUID PRIMARY KEY DEFAULT uuidv7(),
    customer_id UUID NOT NULL
    REFERENCES gata_customers (id) ON DELETE CASCADE,
    name        VARCHAR(200) NOT NULL,
    object_name VARCHAR(120) NOT NULL,
    description VARCHAR(2000),
    metadata    JSONB NOT NULL DEFAULT '{}'::jsonb,
    created     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated     TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at  TIMESTAMPTZ,
    CONSTRAINT gata_projects_object_name_uk UNIQUE (customer_id, object_name),
    CONSTRAINT gata_projects_object_name_ck CHECK (object_name ~ '^[a-z0-9][a-z0-9._-]*$')
    );

CREATE UNIQUE INDEX IF NOT EXISTS gata_projects_name_uk
    ON gata_projects (customer_id, lower(name))
    WHERE deleted_at IS NULL;

CREATE OR REPLACE TRIGGER gata_projects_updated
    BEFORE UPDATE ON gata_projects
                      FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_projects IS
    'Projects: groups of documents belonging to one customer. Soft deleted.';
COMMENT ON COLUMN gata_projects.id IS
    'Project id (UUIDv7).';
COMMENT ON COLUMN gata_projects.customer_id IS
    'Owning customer.';
COMMENT ON COLUMN gata_projects.name IS
    'Display name. Unique (case-insensitive) per customer among projects that are not deleted.';
COMMENT ON COLUMN gata_projects.object_name IS
    'Name used as the second part of object store keys: slug plus the first 8 hex characters of the id. Set on create and never changed.';
COMMENT ON COLUMN gata_projects.description IS
    'Optional description.';
COMMENT ON COLUMN gata_projects.metadata IS
    'Free-form metadata supplied by the API caller.';
COMMENT ON COLUMN gata_projects.created IS
    'When the row was created.';
COMMENT ON COLUMN gata_projects.updated IS
    'When the row was last updated (maintained by trigger).';
COMMENT ON COLUMN gata_projects.deleted_at IS
    'When the project was soft deleted; NULL if active.';

-- ---------------------------------------------------------------------------
-- Documents, versions, runs
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_documents (
                                              id                UUID PRIMARY KEY DEFAULT uuidv7(),
    project_id        UUID NOT NULL
    REFERENCES gata_projects (id) ON DELETE CASCADE,
    original_filename VARCHAR(255) NOT NULL,
    file_ext          VARCHAR(12) NOT NULL
    REFERENCES gata_doctypes (id),
    object_name       VARCHAR(120) NOT NULL,
    active_run_id     UUID,  -- foreign key added after gata_ingestion_runs
    created           TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_documents_object_name_uk UNIQUE (project_id, object_name),
    CONSTRAINT gata_documents_object_name_ck CHECK (object_name ~ '^[a-z0-9][a-z0-9._-]*$')
    );

CREATE UNIQUE INDEX IF NOT EXISTS gata_documents_filename_uk
    ON gata_documents (project_id, lower(original_filename));

CREATE OR REPLACE TRIGGER gata_documents_updated
    BEFORE UPDATE ON gata_documents
                      FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_documents IS
    'Documents: a file identity within a project, identified by its original filename (case-insensitive).';
COMMENT ON COLUMN gata_documents.id IS
    'Document id (UUIDv7).';
COMMENT ON COLUMN gata_documents.project_id IS
    'Owning project.';
COMMENT ON COLUMN gata_documents.original_filename IS
    'Filename as uploaded. Unique (case-insensitive) per project.';
COMMENT ON COLUMN gata_documents.file_ext IS
    'Document type (lowercase extension).';
COMMENT ON COLUMN gata_documents.object_name IS
    'Normalized filename without extension, used as the third part of object store keys. A numeric suffix is added if another document in the project normalizes to the same name. Never changed.';
COMMENT ON COLUMN gata_documents.active_run_id IS
    'Completed run that retrieval uses. Set when a run completes, or manually to roll back. NULL until the first run completes.';
COMMENT ON COLUMN gata_documents.created IS
    'When the row was created.';
COMMENT ON COLUMN gata_documents.updated IS
    'When the row was last updated (maintained by trigger).';

CREATE TABLE IF NOT EXISTS gata_document_versions (
                                                      id           UUID PRIMARY KEY DEFAULT uuidv7(),
    document_id  UUID NOT NULL
    REFERENCES gata_documents (id) ON DELETE CASCADE,
    version_no   INTEGER NOT NULL,
    sha256       CHAR(64) NOT NULL,
    size_bytes   BIGINT NOT NULL,
    content_type VARCHAR(255),
    source_key   VARCHAR(1024) NOT NULL,
    created      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_document_versions_no_uk UNIQUE (document_id, version_no),
    CONSTRAINT gata_document_versions_no_ck CHECK (version_no > 0),
    CONSTRAINT gata_document_versions_sha_ck CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT gata_document_versions_size_ck CHECK (size_bytes >= 0)
    );

CREATE INDEX IF NOT EXISTS gata_document_versions_sha_ix
    ON gata_document_versions (document_id, sha256);

COMMENT ON TABLE gata_document_versions IS
    'Uploaded contents of a document. A new version is created when an upload''s hash differs from the latest version.';
COMMENT ON COLUMN gata_document_versions.id IS
    'Version id (UUIDv7).';
COMMENT ON COLUMN gata_document_versions.document_id IS
    'Owning document.';
COMMENT ON COLUMN gata_document_versions.version_no IS
    'Version number, starting at 1 per document.';
COMMENT ON COLUMN gata_document_versions.sha256 IS
    'SHA-256 of the file, lowercase hex.';
COMMENT ON COLUMN gata_document_versions.size_bytes IS
    'File size in bytes.';
COMMENT ON COLUMN gata_document_versions.content_type IS
    'Content type detected at upload.';
COMMENT ON COLUMN gata_document_versions.source_key IS
    'Bucket-relative object key of the uploaded file.';
COMMENT ON COLUMN gata_document_versions.created IS
    'When the version was uploaded.';

CREATE TABLE IF NOT EXISTS gata_ingestion_runs (
                                                   id               UUID PRIMARY KEY DEFAULT uuidv7(),
    version_id       UUID NOT NULL
    REFERENCES gata_document_versions (id) ON DELETE CASCADE,
    run_no           INTEGER NOT NULL,
    steps            INTEGER[] NOT NULL,
    current_step     INTEGER NOT NULL
    REFERENCES gata_ingestion_steps (id),
    step_status      VARCHAR(10) NOT NULL,
    attempts         INTEGER NOT NULL DEFAULT 0,
    locked_by        VARCHAR(200),
    lease_expires_at TIMESTAMPTZ,
    next_attempt_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    object_prefix    VARCHAR(1024) NOT NULL,
    mineru_task_id   VARCHAR(200),
    mineru_instance  VARCHAR(500),
    error            TEXT,
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated          TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at     TIMESTAMPTZ,
    CONSTRAINT gata_ingestion_runs_no_uk UNIQUE (version_id, run_no),
    CONSTRAINT gata_ingestion_runs_no_ck CHECK (run_no > 0),
    CONSTRAINT gata_ingestion_runs_status_ck
    CHECK (step_status IN ('PENDING', 'RUNNING', 'DONE', 'FAILED')),
    CONSTRAINT gata_ingestion_runs_attempts_ck CHECK (attempts >= 0),
    CONSTRAINT gata_ingestion_runs_step_in_list_ck CHECK (current_step = ANY (steps)),
    CONSTRAINT gata_ingestion_runs_lease_ck
    CHECK (step_status <> 'RUNNING' OR (locked_by IS NOT NULL AND lease_expires_at IS NOT NULL)),
    CONSTRAINT gata_ingestion_runs_completed_ck
    CHECK ((completed_at IS NOT NULL) = (current_step = 100 AND step_status = 'DONE'))
    );

-- Rows the worker may claim: everything except finished and failed runs.
CREATE INDEX IF NOT EXISTS gata_ingestion_runs_work_ix
    ON gata_ingestion_runs (next_attempt_at)
    WHERE step_status <> 'FAILED'
    AND NOT (step_status = 'DONE' AND current_step = 100);

CREATE OR REPLACE TRIGGER gata_ingestion_runs_updated
    BEFORE UPDATE ON gata_ingestion_runs
                      FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_ingestion_runs IS
    'Processing runs of a document version. Also the pipeline work queue: workers claim rows with FOR UPDATE SKIP LOCKED.';
COMMENT ON COLUMN gata_ingestion_runs.id IS
    'Run id (UUIDv7). Every Phase 2 table references it with ON DELETE CASCADE.';
COMMENT ON COLUMN gata_ingestion_runs.version_id IS
    'Document version being processed.';
COMMENT ON COLUMN gata_ingestion_runs.run_no IS
    'Run number, starting at 1 per version.';
COMMENT ON COLUMN gata_ingestion_runs.steps IS
    'Copy of the document type''s step list taken when the run was created.';
COMMENT ON COLUMN gata_ingestion_runs.current_step IS
    'Step the run is on. Must be one of steps.';
COMMENT ON COLUMN gata_ingestion_runs.step_status IS
    'Status of current_step: PENDING (waiting, possibly for a retry), RUNNING (claimed by a worker), DONE (finished; the worker will advance it), FAILED (stopped; needs a retrigger). The run is complete at step 100 with DONE.';
COMMENT ON COLUMN gata_ingestion_runs.attempts IS
    'Attempts made at current_step. Reset when the step succeeds or the run is retriggered.';
COMMENT ON COLUMN gata_ingestion_runs.locked_by IS
    'Worker id holding the lease while step_status is RUNNING.';
COMMENT ON COLUMN gata_ingestion_runs.lease_expires_at IS
    'When the lease ends. A RUNNING row past this time can be claimed by another worker.';
COMMENT ON COLUMN gata_ingestion_runs.next_attempt_at IS
    'Earliest time a PENDING step may be claimed (retry backoff).';
COMMENT ON COLUMN gata_ingestion_runs.object_prefix IS
    'Bucket-relative key prefix for this run''s artifacts.';
COMMENT ON COLUMN gata_ingestion_runs.mineru_task_id IS
    'MinerU task id while parsing, so a restarted worker can resume polling.';
COMMENT ON COLUMN gata_ingestion_runs.mineru_instance IS
    'MinerU base URL the task was submitted to (the router in router mode). All later calls for the task go to this URL.';
COMMENT ON COLUMN gata_ingestion_runs.error IS
    'Last error message.';
COMMENT ON COLUMN gata_ingestion_runs.created IS
    'When the run was created.';
COMMENT ON COLUMN gata_ingestion_runs.updated IS
    'When the row was last updated (maintained by trigger).';
COMMENT ON COLUMN gata_ingestion_runs.completed_at IS
    'When the run reached step 100.';

-- Deferred so that deleting a document (which cascades to its runs) passes the check at commit.
-- DocumentService ensures the active run belongs to the same document and is completed.
-- Constraints have no IF NOT EXISTS, so the catalog is checked first.
DO $do$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'gata_documents_active_run_fk') THEN
ALTER TABLE gata_documents
    ADD CONSTRAINT gata_documents_active_run_fk
        FOREIGN KEY (active_run_id) REFERENCES gata_ingestion_runs (id)
            DEFERRABLE INITIALLY DEFERRED;
END IF;
END;
$do$;

CREATE TABLE IF NOT EXISTS gata_ingestion_step_log (
                                                       id          UUID PRIMARY KEY DEFAULT uuidv7(),
    run_id      UUID NOT NULL
    REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    step        INTEGER NOT NULL
    REFERENCES gata_ingestion_steps (id),
    attempt     INTEGER NOT NULL,
    status      VARCHAR(10) NOT NULL,
    worker_id   VARCHAR(200),
    started_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at TIMESTAMPTZ,
    error       TEXT,
    details     JSONB NOT NULL DEFAULT '{}'::jsonb,
    CONSTRAINT gata_ingestion_step_log_attempt_ck CHECK (attempt > 0),
    CONSTRAINT gata_ingestion_step_log_status_ck CHECK (status IN ('RUNNING', 'DONE', 'FAILED')),
    CONSTRAINT gata_ingestion_step_log_finished_ck CHECK ((status = 'RUNNING') = (finished_at IS NULL))
    );

CREATE INDEX IF NOT EXISTS gata_ingestion_step_log_run_ix
    ON gata_ingestion_step_log (run_id, started_at);

COMMENT ON TABLE gata_ingestion_step_log IS
    'One row per step attempt, for troubleshooting and step timing.';
COMMENT ON COLUMN gata_ingestion_step_log.id IS
    'Log entry id (UUIDv7).';
COMMENT ON COLUMN gata_ingestion_step_log.run_id IS
    'Run the attempt belongs to.';
COMMENT ON COLUMN gata_ingestion_step_log.step IS
    'Step attempted.';
COMMENT ON COLUMN gata_ingestion_step_log.attempt IS
    'Attempt number for this step, starting at 1.';
COMMENT ON COLUMN gata_ingestion_step_log.status IS
    'RUNNING, DONE, or FAILED. An attempt whose worker lost its lease is marked FAILED with the error "lease expired".';
COMMENT ON COLUMN gata_ingestion_step_log.worker_id IS
    'Worker that made the attempt.';
COMMENT ON COLUMN gata_ingestion_step_log.started_at IS
    'When the attempt started.';
COMMENT ON COLUMN gata_ingestion_step_log.finished_at IS
    'When the attempt ended; NULL while RUNNING.';
COMMENT ON COLUMN gata_ingestion_step_log.error IS
    'Error message if the attempt failed.';
COMMENT ON COLUMN gata_ingestion_step_log.details IS
    'Step-specific data, for example MinerU task id, page count, or image count.';

-- ---------------------------------------------------------------------------
-- Export jobs
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_export_jobs (
                                                id               UUID PRIMARY KEY DEFAULT uuidv7(),
    scope            VARCHAR(10) NOT NULL,
    customer_id      UUID NOT NULL
    REFERENCES gata_customers (id) ON DELETE CASCADE,
    project_id       UUID
    REFERENCES gata_projects (id) ON DELETE CASCADE,
    status           VARCHAR(10) NOT NULL DEFAULT 'PENDING',
    locked_by        VARCHAR(200),
    lease_expires_at TIMESTAMPTZ,
    object_key       VARCHAR(1024),
    size_bytes       BIGINT,
    error            TEXT,
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated          TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at     TIMESTAMPTZ,
    CONSTRAINT gata_export_jobs_scope_ck CHECK (
(scope = 'CUSTOMER' AND project_id IS NULL)
    OR (scope = 'PROJECT' AND project_id IS NOT NULL)
    ),
    CONSTRAINT gata_export_jobs_status_ck CHECK (status IN ('PENDING', 'RUNNING', 'DONE', 'FAILED'))
    );

CREATE INDEX IF NOT EXISTS gata_export_jobs_open_ix
    ON gata_export_jobs (created)
    WHERE status IN ('PENDING', 'RUNNING');

CREATE OR REPLACE TRIGGER gata_export_jobs_updated
    BEFORE UPDATE ON gata_export_jobs
                      FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_export_jobs IS
    'Background export jobs that build a customer or project bundle in the object store.';
COMMENT ON COLUMN gata_export_jobs.id IS
    'Export id (UUIDv7).';
COMMENT ON COLUMN gata_export_jobs.scope IS
    'CUSTOMER (all projects of the customer) or PROJECT (one project).';
COMMENT ON COLUMN gata_export_jobs.customer_id IS
    'Customer being exported, or the owner of the exported project.';
COMMENT ON COLUMN gata_export_jobs.project_id IS
    'Project being exported; NULL for a customer export.';
COMMENT ON COLUMN gata_export_jobs.status IS
    'PENDING, RUNNING, DONE, or FAILED.';
COMMENT ON COLUMN gata_export_jobs.locked_by IS
    'Worker id holding the lease while RUNNING.';
COMMENT ON COLUMN gata_export_jobs.lease_expires_at IS
    'When the lease ends; a RUNNING job past this time can be claimed again.';
COMMENT ON COLUMN gata_export_jobs.object_key IS
    'Bucket-relative key of the finished bundle.';
COMMENT ON COLUMN gata_export_jobs.size_bytes IS
    'Size of the finished bundle in bytes.';
COMMENT ON COLUMN gata_export_jobs.error IS
    'Error message if the export failed.';
COMMENT ON COLUMN gata_export_jobs.created IS
    'When the export was requested.';
COMMENT ON COLUMN gata_export_jobs.updated IS
    'When the row was last updated (maintained by trigger).';
COMMENT ON COLUMN gata_export_jobs.completed_at IS
    'When the bundle was finished.';

-- ---------------------------------------------------------------------------
-- Reporting view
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
       r.completed_at
FROM gata_ingestion_runs r
         JOIN gata_document_versions v ON v.id = r.version_id
         JOIN gata_documents d         ON d.id = v.document_id
         JOIN gata_projects p          ON p.id = d.project_id
         JOIN gata_customers c         ON c.id = p.customer_id
         JOIN gata_ingestion_steps s   ON s.id = r.current_step
WHERE c.deleted_at IS NULL
  AND p.deleted_at IS NULL;

COMMENT ON VIEW v_gata_ingestion_details IS
    'One row per ingestion run with its customer, project, document, version, and current step. Excludes soft-deleted customers and projects.';
COMMENT ON COLUMN v_gata_ingestion_details.is_active IS
    'True when this run is the document''s active run (the one retrieval uses).';
COMMENT ON COLUMN v_gata_ingestion_details.current_step_code IS
    'Code of the step the run is on.';
