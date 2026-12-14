-- GATA sources: where a project's documents come from (uploads, the project's folder in the source
-- inbox bucket, later Confluence, Google Drive and Jira), the syncs that keep them current, and document retirement.
-- Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- Sources
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_sources (
    id               UUID PRIMARY KEY DEFAULT uuidv7(),
    project_id       UUID NOT NULL
                     REFERENCES gata_projects (id) ON DELETE CASCADE,
    type             VARCHAR(20) NOT NULL,
    name             VARCHAR(200) NOT NULL,
    config           JSONB NOT NULL DEFAULT '{}'::jsonb,
    secret_ref       VARCHAR(200),
    sync_interval    INTERVAL,
    next_sync_at     TIMESTAMPTZ,
    cursor           TEXT,
    locked_by        VARCHAR(200),
    lease_expires_at TIMESTAMPTZ,
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated          TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at       TIMESTAMPTZ,
    CONSTRAINT gata_sources_type_ck CHECK (type IN ('UPLOAD', 'OBJECT_STORE', 'CONFLUENCE', 'GDRIVE', 'JIRA')),
    CONSTRAINT gata_sources_name_ck CHECK (btrim(name) <> ''),
    CONSTRAINT gata_sources_config_ck CHECK (jsonb_typeof(config) = 'object'),
    CONSTRAINT gata_sources_secret_ref_ck CHECK (secret_ref IS NULL OR secret_ref ~ '^[A-Za-z_][A-Za-z0-9_.]*$'),
    CONSTRAINT gata_sources_interval_ck CHECK (sync_interval IS NULL OR sync_interval >= INTERVAL '1 minute'),
    CONSTRAINT gata_sources_upload_ck CHECK (type <> 'UPLOAD' OR (sync_interval IS NULL AND next_sync_at IS NULL)),
    CONSTRAINT gata_sources_lease_ck CHECK ((locked_by IS NULL) = (lease_expires_at IS NULL))
);

-- Names are unique among a project's live pulled sources. The upload source is left out, so a
-- source someone named "Uploads" never stops the first upload from creating it.
CREATE UNIQUE INDEX IF NOT EXISTS gata_sources_name_uk
    ON gata_sources (project_id, lower(name))
    WHERE deleted_at IS NULL AND type <> 'UPLOAD';

-- One upload source per project, created by the first upload.
CREATE UNIQUE INDEX IF NOT EXISTS gata_sources_upload_uk
    ON gata_sources (project_id)
    WHERE type = 'UPLOAD';

-- The scheduler's claim: live sources whose next sync is due.
CREATE INDEX IF NOT EXISTS gata_sources_due_ix
    ON gata_sources (next_sync_at)
    WHERE deleted_at IS NULL AND next_sync_at IS NOT NULL;

CREATE OR REPLACE TRIGGER gata_sources_updated
    BEFORE UPDATE ON gata_sources
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_sources IS
    'Where a project''s documents come from. UPLOAD is the API upload (one per project, created by the first upload); the other types are pulled by syncs. Sources are soft deleted; their documents are retired then.';
COMMENT ON COLUMN gata_sources.id IS
    'Source id (UUIDv7).';
COMMENT ON COLUMN gata_sources.project_id IS
    'Project the source''s documents belong to.';
COMMENT ON COLUMN gata_sources.type IS
    'UPLOAD, OBJECT_STORE (the project''s folder in the source inbox bucket), CONFLUENCE, GDRIVE, or JIRA. Decides which connector lists and fetches the items.';
COMMENT ON COLUMN gata_sources.name IS
    'Readable name, unique (case-insensitive) among the project''s live pulled sources. The upload source is named Uploads.';
COMMENT ON COLUMN gata_sources.config IS
    'Connector settings as a JSON object, for example {"prefix": "manuals/"} for OBJECT_STORE. Checked by the connector when the source is created or changed. Never holds a secret.';
COMMENT ON COLUMN gata_sources.secret_ref IS
    'Name of the environment variable (or Spring property) holding the credential, for example GATA_SOURCE_CONFLUENCE_TOKEN. The secret itself is never stored in the database or returned by the API.';
COMMENT ON COLUMN gata_sources.sync_interval IS
    'Time between scheduled syncs, at least one minute; NULL for manual syncs only. Always NULL for UPLOAD.';
COMMENT ON COLUMN gata_sources.next_sync_at IS
    'When the scheduler next starts a sync; NULL without an interval. Set to now() when an interval is set, and to the end of a sync plus the interval after each sync.';
COMMENT ON COLUMN gata_sources.cursor IS
    'Change-feed position for connectors that support one; NULL for connectors that list everything on every sync.';
COMMENT ON COLUMN gata_sources.locked_by IS
    'Instance running a sync of the source; NULL when none is running.';
COMMENT ON COLUMN gata_sources.lease_expires_at IS
    'When the running sync''s lease ends unless renewed. An expired lease means its instance stopped; another instance may take the source over.';
COMMENT ON COLUMN gata_sources.created IS
    'When the row was created.';
COMMENT ON COLUMN gata_sources.updated IS
    'When the row was last updated (maintained by trigger).';
COMMENT ON COLUMN gata_sources.deleted_at IS
    'When the source was soft deleted; NULL if live.';

-- ---------------------------------------------------------------------------
-- Syncs
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_source_syncs (
    id             UUID PRIMARY KEY DEFAULT uuidv7(),
    source_id      UUID NOT NULL
                   REFERENCES gata_sources (id) ON DELETE CASCADE,
    trigger        VARCHAR(10) NOT NULL,
    status         VARCHAR(10) NOT NULL DEFAULT 'RUNNING',
    allow_retire   BOOLEAN NOT NULL DEFAULT false,
    worker_id      VARCHAR(200) NOT NULL,
    started_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at    TIMESTAMPTZ,
    listed         INTEGER NOT NULL DEFAULT 0,
    new_documents  INTEGER NOT NULL DEFAULT 0,
    new_versions   INTEGER NOT NULL DEFAULT 0,
    unchanged      INTEGER NOT NULL DEFAULT 0,
    token_only     INTEGER NOT NULL DEFAULT 0,
    restored       INTEGER NOT NULL DEFAULT 0,
    retired        INTEGER NOT NULL DEFAULT 0,
    retire_blocked INTEGER NOT NULL DEFAULT 0,
    skipped        INTEGER NOT NULL DEFAULT 0,
    unsupported    INTEGER NOT NULL DEFAULT 0,
    failed         INTEGER NOT NULL DEFAULT 0,
    error          TEXT,
    failures       JSONB NOT NULL DEFAULT '[]'::jsonb,
    CONSTRAINT gata_source_syncs_trigger_ck CHECK (trigger IN ('SCHEDULE', 'API')),
    CONSTRAINT gata_source_syncs_status_ck CHECK (status IN ('RUNNING', 'DONE', 'BLOCKED', 'FAILED')),
    CONSTRAINT gata_source_syncs_finished_ck CHECK ((status = 'RUNNING') = (finished_at IS NULL)),
    CONSTRAINT gata_source_syncs_error_ck CHECK (status <> 'FAILED' OR error IS NOT NULL),
    CONSTRAINT gata_source_syncs_failures_ck CHECK (jsonb_typeof(failures) = 'array')
);

CREATE INDEX IF NOT EXISTS gata_source_syncs_source_ix
    ON gata_source_syncs (source_id, started_at DESC);

COMMENT ON TABLE gata_source_syncs IS
    'One row per sync of a pulled source: what it found and what it did. Written RUNNING when the sync starts and finished when it ends; a RUNNING row whose source lease expired is closed as FAILED when the source is claimed again.';
COMMENT ON COLUMN gata_source_syncs.id IS
    'Sync id (UUIDv7).';
COMMENT ON COLUMN gata_source_syncs.source_id IS
    'Source that was synced.';
COMMENT ON COLUMN gata_source_syncs.trigger IS
    'SCHEDULE (the source''s interval) or API (POST /sources/{id}/sync).';
COMMENT ON COLUMN gata_source_syncs.status IS
    'RUNNING; DONE; BLOCKED (finished, but retirements over the limit were not applied); FAILED (the listing or the sync itself failed; nothing was retired).';
COMMENT ON COLUMN gata_source_syncs.allow_retire IS
    'True when the sync was started with allowRetire=all, which lifts the retirement limit.';
COMMENT ON COLUMN gata_source_syncs.worker_id IS
    'Instance that ran the sync.';
COMMENT ON COLUMN gata_source_syncs.started_at IS
    'When the sync started.';
COMMENT ON COLUMN gata_source_syncs.finished_at IS
    'When it finished; NULL while RUNNING.';
COMMENT ON COLUMN gata_source_syncs.listed IS
    'Items the source listed.';
COMMENT ON COLUMN gata_source_syncs.new_documents IS
    'Items seen for the first time: new documents.';
COMMENT ON COLUMN gata_source_syncs.new_versions IS
    'Items whose content changed: new versions.';
COMMENT ON COLUMN gata_source_syncs.unchanged IS
    'Items whose version token was unchanged: not downloaded.';
COMMENT ON COLUMN gata_source_syncs.token_only IS
    'Items whose token changed but whose content hash did not: downloaded, no new version.';
COMMENT ON COLUMN gata_source_syncs.restored IS
    'Documents retired as MISSING or PARENT that were listed again and made active.';
COMMENT ON COLUMN gata_source_syncs.retired IS
    'Documents retired by the sync: missing from the listing, and their children.';
COMMENT ON COLUMN gata_source_syncs.retire_blocked IS
    'Documents the sync would have retired but did not, because they exceeded the retirement limit (status BLOCKED).';
COMMENT ON COLUMN gata_source_syncs.skipped IS
    'Listed items whose document was retired by hand (MANUAL): left retired.';
COMMENT ON COLUMN gata_source_syncs.unsupported IS
    'Listed items whose extension GATA does not process: ignored.';
COMMENT ON COLUMN gata_source_syncs.failed IS
    'Listed items that could not be fetched or stored; see failures. They are not retired.';
COMMENT ON COLUMN gata_source_syncs.error IS
    'Why a FAILED sync failed, or why a BLOCKED sync retired nothing.';
COMMENT ON COLUMN gata_source_syncs.failures IS
    'Failed items as a JSON array of {externalId, title, reason}, capped at gata.sources.max-recorded-failures entries.';

-- ---------------------------------------------------------------------------
-- Documents: identity within a source, source record, lifecycle
-- ---------------------------------------------------------------------------

ALTER TABLE gata_documents
    ADD COLUMN IF NOT EXISTS source_id UUID REFERENCES gata_sources (id) ON DELETE CASCADE,
    ADD COLUMN IF NOT EXISTS external_id VARCHAR(1024),
    ADD COLUMN IF NOT EXISTS source_url TEXT,
    ADD COLUMN IF NOT EXISTS source_path TEXT,
    ADD COLUMN IF NOT EXISTS parent_document_id UUID REFERENCES gata_documents (id) ON DELETE CASCADE,
    ADD COLUMN IF NOT EXISTS version_token VARCHAR(512),
    ADD COLUMN IF NOT EXISTS status VARCHAR(10) NOT NULL DEFAULT 'ACTIVE',
    ADD COLUMN IF NOT EXISTS retired_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS retired_reason VARCHAR(10);

-- Documents uploaded before sources existed belong to their project's upload source, identified
-- by their lowercased filename as uploads are.
INSERT INTO gata_sources (project_id, type, name)
SELECT DISTINCT d.project_id, 'UPLOAD', 'Uploads'
FROM gata_documents d
WHERE d.source_id IS NULL
ON CONFLICT DO NOTHING;

UPDATE gata_documents d
SET source_id   = s.id,
    external_id = lower(d.original_filename)
FROM gata_sources s
WHERE d.source_id IS NULL
  AND s.project_id = d.project_id
  AND s.type = 'UPLOAD';

ALTER TABLE gata_documents
    ALTER COLUMN source_id SET NOT NULL,
    ALTER COLUMN external_id SET NOT NULL;

ALTER TABLE gata_documents DROP CONSTRAINT IF EXISTS gata_documents_status_ck;
ALTER TABLE gata_documents ADD CONSTRAINT gata_documents_status_ck
    CHECK (status IN ('ACTIVE', 'RETIRED'));
ALTER TABLE gata_documents DROP CONSTRAINT IF EXISTS gata_documents_retired_ck;
ALTER TABLE gata_documents ADD CONSTRAINT gata_documents_retired_ck
    CHECK ((status = 'RETIRED') = (retired_at IS NOT NULL AND retired_reason IS NOT NULL)
           AND (retired_reason IS NULL OR retired_reason IN ('MISSING', 'MANUAL', 'PARENT')));
ALTER TABLE gata_documents DROP CONSTRAINT IF EXISTS gata_documents_parent_ck;
ALTER TABLE gata_documents ADD CONSTRAINT gata_documents_parent_ck
    CHECK (parent_document_id IS DISTINCT FROM id);

-- A title is no longer unique: two sources may both have a "Manual.pdf".
DROP INDEX IF EXISTS gata_documents_filename_uk;

CREATE UNIQUE INDEX IF NOT EXISTS gata_documents_source_uk
    ON gata_documents (source_id, external_id);

CREATE INDEX IF NOT EXISTS gata_documents_parent_ix
    ON gata_documents (parent_document_id)
    WHERE parent_document_id IS NOT NULL;

COMMENT ON TABLE gata_documents IS
    'Documents: one item of a source, identified within it by external_id. Upload and sync share one ingest path, so versions and runs do not depend on where the item came from. Retired documents keep their versions and runs but are not searched or released.';
COMMENT ON COLUMN gata_documents.original_filename IS
    'Title of the item as its source names it last (an upload''s filename, a Drive file name, a page title). May change, and is not unique in the project.';
COMMENT ON COLUMN gata_documents.file_ext IS
    'Document type (lowercase extension) of the latest version. Each run copies its step list from its version''s type when it is created.';
COMMENT ON COLUMN gata_documents.object_name IS
    'Normalized title without extension, used as the third part of object store keys. Derived when the document is created, with a numeric suffix if another document in the project normalizes to the same name. Never changed, so keys stay valid when the title changes.';
COMMENT ON COLUMN gata_documents.source_id IS
    'Source the document belongs to.';
COMMENT ON COLUMN gata_documents.external_id IS
    'The source''s id for the item, unique within the source: the lowercased filename for UPLOAD, the key below the source''s inbox folder for OBJECT_STORE, the page, file, or issue id for the others.';
COMMENT ON COLUMN gata_documents.source_url IS
    'Link to the item in its source, shown with citations; NULL for sources without links (UPLOAD, OBJECT_STORE).';
COMMENT ON COLUMN gata_documents.source_path IS
    'Where the item sits in its source: a folder path or a page breadcrumb, shown with citations; NULL when the source has none.';
COMMENT ON COLUMN gata_documents.parent_document_id IS
    'Page or issue an attachment belongs to; NULL for top-level items. A child follows its parent''s lifecycle.';
COMMENT ON COLUMN gata_documents.version_token IS
    'Latest version token seen for the item (an object''s ETag and size, a Drive version, a Confluence version number; the SHA-256 for uploads). An unchanged token means the item is not downloaded again.';
COMMENT ON COLUMN gata_documents.status IS
    'ACTIVE, or RETIRED: not searched and not in releases, with its versions, runs, and active_run_id kept so restoring it needs no reprocessing.';
COMMENT ON COLUMN gata_documents.retired_at IS
    'When the document was retired; NULL when ACTIVE.';
COMMENT ON COLUMN gata_documents.retired_reason IS
    'MISSING (absent from a complete listing), MANUAL (POST /documents/{id}/retire, or its source deleted), or PARENT (its parent was retired); NULL when ACTIVE. A sync restores MISSING and PARENT documents it lists again, never MANUAL ones.';

-- ---------------------------------------------------------------------------
-- Versions: the source revision each version came from
-- ---------------------------------------------------------------------------

ALTER TABLE gata_document_versions
    ADD COLUMN IF NOT EXISTS version_token VARCHAR(512),
    ADD COLUMN IF NOT EXISTS source_modified_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS source_metadata JSONB NOT NULL DEFAULT '{}'::jsonb;

ALTER TABLE gata_document_versions DROP CONSTRAINT IF EXISTS gata_document_versions_metadata_ck;
ALTER TABLE gata_document_versions ADD CONSTRAINT gata_document_versions_metadata_ck
    CHECK (jsonb_typeof(source_metadata) = 'object');

COMMENT ON TABLE gata_document_versions IS
    'Contents of a document. A new version is created when an item''s content hash differs from the latest version.';
COMMENT ON COLUMN gata_document_versions.content_type IS
    'Content type detected from the content when the version was stored.';
COMMENT ON COLUMN gata_document_versions.source_key IS
    'Bucket-relative object key of the stored file.';
COMMENT ON COLUMN gata_document_versions.created IS
    'When the version was stored.';
COMMENT ON COLUMN gata_document_versions.version_token IS
    'The source''s version token of the revision this version came from (the SHA-256 for uploads).';
COMMENT ON COLUMN gata_document_versions.source_modified_at IS
    'When the source says the item was last changed, if it says; NULL for uploads.';
COMMENT ON COLUMN gata_document_versions.source_metadata IS
    'What the connector reported beyond the stored fields (permissions, labels, owners, markings), as a JSON object. Kept in GATA-IN; not part of releases.';

-- ---------------------------------------------------------------------------
-- Active rows follow the document's active run and status
-- ---------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION gata_documents_active_chunks() RETURNS trigger
LANGUAGE plpgsql AS $fn$
BEGIN
    UPDATE gata_chunks c
    SET active = (c.ingestion_run_id = NEW.active_run_id AND NEW.status = 'ACTIVE')
    WHERE c.document_id = NEW.id
      AND c.ingestion_run_id IN (OLD.active_run_id, NEW.active_run_id);

    UPDATE gata_chunk_embeddings e
    SET active = c.active
    FROM gata_chunks c
    WHERE e.chunk_id = c.id
      AND c.document_id = NEW.id
      AND c.ingestion_run_id IN (OLD.active_run_id, NEW.active_run_id)
      AND e.active IS DISTINCT FROM c.active;
    RETURN NULL;
END;
$fn$;

COMMENT ON FUNCTION gata_documents_active_chunks() IS
    'Trigger function that sets active on the chunks and vectors of the document''s previous and new active run, in the transaction that changes active_run_id or status: chunks are active only for the active run of an ACTIVE document. Covers a completed run, a rollback by hand, retiring, and restoring.';

DROP TRIGGER IF EXISTS gata_documents_active_chunks ON gata_documents;
CREATE TRIGGER gata_documents_active_chunks
    AFTER UPDATE OF active_run_id, status ON gata_documents
    FOR EACH ROW
    WHEN (OLD.active_run_id IS DISTINCT FROM NEW.active_run_id OR OLD.status IS DISTINCT FROM NEW.status)
    EXECUTE FUNCTION gata_documents_active_chunks();

CREATE OR REPLACE FUNCTION gata_chunks_fill() RETURNS trigger
LANGUAGE plpgsql AS $fn$
BEGIN
    SELECT d.project_id, d.id, coalesce(d.active_run_id = NEW.ingestion_run_id AND d.status = 'ACTIVE', false)
    INTO NEW.project_id, NEW.document_id, NEW.active
    FROM gata_ingestion_runs r
    JOIN gata_document_versions v ON v.id = r.version_id
    JOIN gata_documents d ON d.id = v.document_id
    WHERE r.id = NEW.ingestion_run_id;
    RETURN NEW;
END;
$fn$;

COMMENT ON FUNCTION gata_chunks_fill() IS
    'Trigger function that sets a new chunk''s project_id, document_id, and active from its run, so they cannot disagree with the run whatever the inserting code passes. A chunk written for the active run of an ACTIVE document (a refresh of it) is active at once; one written for a retired document is not.';

COMMENT ON COLUMN gata_chunks.active IS
    'True when the run is its document''s active run (gata_documents.active_run_id) and the document is ACTIVE. Maintained by triggers; searches and their indexes cover active chunks only.';
