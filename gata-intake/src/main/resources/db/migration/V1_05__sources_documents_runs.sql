-- GATA schema 5/10: where documents come from (sources and their syncs), documents and their
-- versions, ingestion runs (also the pipeline work queue), and what each step attempt did.

-- ---------------------------------------------------------------------------
-- Sources
-- ---------------------------------------------------------------------------

CREATE TABLE gata_sources (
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
CREATE UNIQUE INDEX gata_sources_name_uk
    ON gata_sources (project_id, lower(name))
    WHERE deleted_at IS NULL AND type <> 'UPLOAD';

-- One upload source per project, created by the first upload.
CREATE UNIQUE INDEX gata_sources_upload_uk
    ON gata_sources (project_id)
    WHERE type = 'UPLOAD';

-- The scheduler's claim: live sources whose next sync is due.
CREATE INDEX gata_sources_due_ix
    ON gata_sources (next_sync_at)
    WHERE deleted_at IS NULL AND next_sync_at IS NOT NULL;

CREATE TRIGGER gata_sources_updated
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

CREATE TABLE gata_source_syncs (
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

CREATE INDEX gata_source_syncs_source_ix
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
-- Documents and versions
-- ---------------------------------------------------------------------------

CREATE TABLE gata_documents (
    id                    UUID PRIMARY KEY DEFAULT uuidv7(),
    project_id            UUID NOT NULL
                          REFERENCES gata_projects (id) ON DELETE CASCADE,
    source_id             UUID NOT NULL
                          REFERENCES gata_sources (id) ON DELETE CASCADE,
    external_id           VARCHAR(1024) NOT NULL,
    parent_document_id    UUID
                          REFERENCES gata_documents (id) ON DELETE CASCADE,
    original_filename     VARCHAR(255) NOT NULL,
    file_ext              VARCHAR(12) NOT NULL
                          REFERENCES gata_doctypes (id),
    object_name           VARCHAR(120) NOT NULL,
    source_url            TEXT,
    source_path           TEXT,
    version_token         VARCHAR(512),
    status                VARCHAR(10) NOT NULL DEFAULT 'ACTIVE',
    retired_at            TIMESTAMPTZ,
    retired_reason        VARCHAR(10),
    release_required      BOOLEAN NOT NULL DEFAULT true,
    extraction_profile_id UUID,
    active_run_id         UUID,  -- foreign key added after gata_ingestion_runs
    created               TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated               TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_documents_profile_fk
        FOREIGN KEY (extraction_profile_id) REFERENCES gata_extraction_profiles (id),
    CONSTRAINT gata_documents_object_name_uk UNIQUE (project_id, object_name),
    CONSTRAINT gata_documents_object_name_ck CHECK (object_name ~ '^[a-z0-9][a-z0-9._-]*$'),
    CONSTRAINT gata_documents_status_ck CHECK (status IN ('ACTIVE', 'RETIRED')),
    CONSTRAINT gata_documents_retired_ck
        CHECK ((status = 'RETIRED') = (retired_at IS NOT NULL AND retired_reason IS NOT NULL)
               AND (retired_reason IS NULL OR retired_reason IN ('MISSING', 'MANUAL', 'PARENT'))),
    CONSTRAINT gata_documents_parent_ck CHECK (parent_document_id IS DISTINCT FROM id)
);

CREATE UNIQUE INDEX gata_documents_source_uk
    ON gata_documents (source_id, external_id);

CREATE INDEX gata_documents_parent_ix
    ON gata_documents (parent_document_id)
    WHERE parent_document_id IS NOT NULL;

CREATE TRIGGER gata_documents_updated
    BEFORE UPDATE ON gata_documents
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_documents IS
    'Documents: one item of a source, identified within it by external_id. Upload and sync share one ingest path, so versions and runs do not depend on where the item came from. Retired documents keep their versions and runs but are not searched or released.';
COMMENT ON COLUMN gata_documents.id IS
    'Document id (UUIDv7).';
COMMENT ON COLUMN gata_documents.project_id IS
    'Owning project.';
COMMENT ON COLUMN gata_documents.source_id IS
    'Source the document belongs to.';
COMMENT ON COLUMN gata_documents.external_id IS
    'The source''s id for the item, unique within the source: the lowercased filename for UPLOAD, the key below the source''s inbox folder for OBJECT_STORE, the page, file, or issue id for the others.';
COMMENT ON COLUMN gata_documents.parent_document_id IS
    'Page or issue an attachment belongs to; NULL for top-level items. A child follows its parent''s lifecycle.';
COMMENT ON COLUMN gata_documents.original_filename IS
    'Title of the item as its source names it last (an upload''s filename, a Drive file name, a page title). May change, and is not unique in the project.';
COMMENT ON COLUMN gata_documents.file_ext IS
    'Document type (lowercase extension) of the latest version. Each run copies its step list from its version''s type when it is created.';
COMMENT ON COLUMN gata_documents.object_name IS
    'Normalized title without extension, used as the third part of object store keys. Derived when the document is created, with a numeric suffix if another document in the project normalizes to the same name. Never changed, so keys stay valid when the title changes.';
COMMENT ON COLUMN gata_documents.source_url IS
    'Link to the item in its source, shown with citations; NULL for sources without links (UPLOAD, OBJECT_STORE).';
COMMENT ON COLUMN gata_documents.source_path IS
    'Where the item sits in its source: a folder path or a page breadcrumb, shown with citations; NULL when the source has none.';
COMMENT ON COLUMN gata_documents.version_token IS
    'Latest version token seen for the item (an object''s ETag and size, a Drive version, a Confluence version number; the SHA-256 for uploads). An unchanged token means the item is not downloaded again.';
COMMENT ON COLUMN gata_documents.status IS
    'ACTIVE, or RETIRED: not searched and not in releases, with its versions, runs, and active_run_id kept so restoring it needs no reprocessing.';
COMMENT ON COLUMN gata_documents.retired_at IS
    'When the document was retired; NULL when ACTIVE.';
COMMENT ON COLUMN gata_documents.retired_reason IS
    'MISSING (absent from a complete listing), MANUAL (POST /documents/{id}/retire, or its source deleted), or PARENT (its parent was retired); NULL when ACTIVE. A sync restores MISSING and PARENT documents it lists again, never MANUAL ones.';
COMMENT ON COLUMN gata_documents.release_required IS
    'True when a release of the project cannot be built without this document: a required document that does not qualify (no completed run, missing vectors) fails the build. False lets a QA or VALIDATION release leave it out and be marked incomplete.';
COMMENT ON COLUMN gata_documents.extraction_profile_id IS
    'Profile version chosen for this document, overriding the project''s candidates for its runs that have not yet recorded a profile. Any profile visible to the customer. NULL: the project''s candidates decide.';
COMMENT ON COLUMN gata_documents.active_run_id IS
    'Completed run that retrieval uses. Set when a run completes, or manually to roll back. NULL until the first run completes.';
COMMENT ON COLUMN gata_documents.created IS
    'When the row was created.';
COMMENT ON COLUMN gata_documents.updated IS
    'When the row was last updated (maintained by trigger).';

CREATE TABLE gata_document_versions (
    id                 UUID PRIMARY KEY DEFAULT uuidv7(),
    document_id        UUID NOT NULL
                       REFERENCES gata_documents (id) ON DELETE CASCADE,
    version_no         INTEGER NOT NULL,
    sha256             CHAR(64) NOT NULL,
    size_bytes         BIGINT NOT NULL,
    content_type       VARCHAR(255),
    source_key         VARCHAR(1024) NOT NULL,
    version_token      VARCHAR(512),
    source_modified_at TIMESTAMPTZ,
    source_metadata    JSONB NOT NULL DEFAULT '{}'::jsonb,
    created            TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_document_versions_no_uk UNIQUE (document_id, version_no),
    CONSTRAINT gata_document_versions_no_ck CHECK (version_no > 0),
    CONSTRAINT gata_document_versions_sha_ck CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT gata_document_versions_size_ck CHECK (size_bytes >= 0),
    CONSTRAINT gata_document_versions_metadata_ck CHECK (jsonb_typeof(source_metadata) = 'object')
);

CREATE INDEX gata_document_versions_sha_ix
    ON gata_document_versions (document_id, sha256);

COMMENT ON TABLE gata_document_versions IS
    'Contents of a document. A new version is created when an item''s content hash differs from the latest version.';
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
    'Content type detected from the content when the version was stored.';
COMMENT ON COLUMN gata_document_versions.source_key IS
    'Bucket-relative object key of the stored file.';
COMMENT ON COLUMN gata_document_versions.version_token IS
    'The source''s version token of the revision this version came from (the SHA-256 for uploads).';
COMMENT ON COLUMN gata_document_versions.source_modified_at IS
    'When the source says the item was last changed, if it says; NULL for uploads.';
COMMENT ON COLUMN gata_document_versions.source_metadata IS
    'What the connector reported beyond the stored fields (permissions, labels, owners, markings), as a JSON object. Kept in GATA-IN; not part of releases.';
COMMENT ON COLUMN gata_document_versions.created IS
    'When the version was stored.';

-- ---------------------------------------------------------------------------
-- Ingestion runs
-- ---------------------------------------------------------------------------

CREATE TABLE gata_ingestion_runs (
    id                    UUID PRIMARY KEY DEFAULT uuidv7(),
    version_id            UUID NOT NULL
                          REFERENCES gata_document_versions (id) ON DELETE CASCADE,
    run_no                INTEGER NOT NULL,
    steps                 INTEGER[] NOT NULL,
    optional_steps        INTEGER[] NOT NULL DEFAULT '{}',
    current_step          INTEGER NOT NULL
                          REFERENCES gata_ingestion_steps (id),
    step_status           VARCHAR(10) NOT NULL,
    attempts              INTEGER NOT NULL DEFAULT 0,
    locked_by             VARCHAR(200),
    lease_expires_at      TIMESTAMPTZ,
    next_attempt_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    hold_after_step       INTEGER,
    lane                  VARCHAR(40),
    lane_entered_at       TIMESTAMPTZ,
    object_prefix         VARCHAR(1024) NOT NULL,
    mineru_task_id        VARCHAR(200),
    mineru_instance       VARCHAR(500),
    extraction_profile_id UUID,
    question_profile_id   UUID,
    question_settings     JSONB,
    printed_document_id   TEXT,
    refresh_mode          VARCHAR(10),
    refresh_requested_at  TIMESTAMPTZ,
    error                 TEXT,
    created               TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated               TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at          TIMESTAMPTZ,
    CONSTRAINT gata_ingestion_runs_hold_fk
        FOREIGN KEY (hold_after_step) REFERENCES gata_ingestion_steps (id),
    CONSTRAINT gata_ingestion_runs_profile_fk
        FOREIGN KEY (extraction_profile_id) REFERENCES gata_extraction_profiles (id),
    CONSTRAINT gata_ingestion_runs_question_profile_fk
        FOREIGN KEY (question_profile_id) REFERENCES gata_question_profiles (id),
    CONSTRAINT gata_ingestion_runs_no_uk UNIQUE (version_id, run_no),
    CONSTRAINT gata_ingestion_runs_no_ck CHECK (run_no > 0),
    CONSTRAINT gata_ingestion_runs_status_ck
        CHECK (step_status IN ('PENDING', 'RUNNING', 'DONE', 'FAILED')),
    CONSTRAINT gata_ingestion_runs_attempts_ck CHECK (attempts >= 0),
    CONSTRAINT gata_ingestion_runs_step_in_list_ck CHECK (current_step = ANY (steps)),
    CONSTRAINT gata_ingestion_runs_optional_ck
        CHECK (optional_steps <@ steps AND NOT (optional_steps && ARRAY[gata_first_step(), gata_last_step()])),
    CONSTRAINT gata_ingestion_runs_lease_ck
        CHECK (step_status <> 'RUNNING' OR (locked_by IS NOT NULL AND lease_expires_at IS NOT NULL)),
    CONSTRAINT gata_ingestion_runs_completed_ck
        CHECK ((completed_at IS NOT NULL) = (current_step = gata_last_step() AND step_status = 'DONE')),
    CONSTRAINT gata_ingestion_runs_question_settings_ck
        CHECK (question_settings IS NULL OR jsonb_typeof(question_settings) = 'object'),
    CONSTRAINT gata_ingestion_runs_refresh_ck
        CHECK ((refresh_mode IS NULL) = (refresh_requested_at IS NULL)
               AND (refresh_mode IS NULL OR refresh_mode IN ('STALE', 'ALL', 'FAILED'))),
    -- A failed or completed run holds no lane slot; one that did would keep the lane full for good.
    CONSTRAINT gata_ingestion_runs_lane_ck
        CHECK ((lane IS NULL) = (lane_entered_at IS NULL)
               AND (lane IS NULL OR (lane ~ '^[a-z][a-z0-9-]{0,39}$'
                                     AND step_status <> 'FAILED' AND completed_at IS NULL)))
);

-- Rows the worker may claim: everything except finished and failed runs.
CREATE INDEX gata_ingestion_runs_work_ix
    ON gata_ingestion_runs (next_attempt_at)
    WHERE step_status <> 'FAILED'
      AND NOT (step_status = 'DONE' AND current_step = gata_last_step());

-- Range scans of the metrics endpoints: runs by creation.
CREATE INDEX gata_ingestion_runs_created_ix
    ON gata_ingestion_runs (created);

-- A lane's occupancy, counted on every admission.
CREATE INDEX gata_ingestion_runs_lane_ix
    ON gata_ingestion_runs (lane)
    WHERE lane IS NOT NULL;

-- The step a claim of the row would run, or NULL when the row is not claimable now. One definition
-- for the worker's claim and its lane admission (RunRepository), so the two cannot drift apart.
CREATE OR REPLACE FUNCTION gata_claim_step(steps INTEGER[], current_step INTEGER, step_status TEXT,
                                           next_attempt_at TIMESTAMPTZ, lease_expires_at TIMESTAMPTZ,
                                           hold_after_step INTEGER) RETURNS INTEGER
LANGUAGE sql STABLE AS $fn$
SELECT CASE
           WHEN step_status = 'DONE' AND current_step <> gata_last_step()
                AND (hold_after_step IS NULL
                     OR steps[array_position(steps, current_step) + 1] <= hold_after_step)
               THEN steps[array_position(steps, current_step) + 1]
           WHEN step_status = 'PENDING' AND next_attempt_at <= now() THEN current_step
           WHEN step_status = 'RUNNING' AND lease_expires_at < now() THEN current_step
       END
$fn$;

COMMENT ON FUNCTION gata_claim_step(INTEGER[], INTEGER, TEXT, TIMESTAMPTZ, TIMESTAMPTZ, INTEGER) IS
    'The step a worker would run if it claimed the run now: the next step of a DONE run that is not complete and not stopped at its hold point, the current step of a PENDING run whose retry time has come or of a RUNNING run whose lease expired; NULL otherwise. Stable, not immutable: it reads now().';

CREATE TRIGGER gata_ingestion_runs_updated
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
    'The run''s step list, copied from gata_map_ingestion_steps when the run was created and again when it was last refreshed, so a refresh runs steps added to the pipeline since.';
COMMENT ON COLUMN gata_ingestion_runs.optional_steps IS
    'Copy of the document type''s optional_steps, taken together with steps: steps of this run that are skipped (outcome SKIPPED) instead of failing the run.';
COMMENT ON COLUMN gata_ingestion_runs.current_step IS
    'Step the run is on. Must be one of steps.';
COMMENT ON COLUMN gata_ingestion_runs.step_status IS
    'Status of current_step: PENDING (waiting, possibly for a retry), RUNNING (claimed by a worker), DONE (finished; the worker will advance it), FAILED (stopped; needs a retrigger). The run is complete at step 1000 with DONE.';
COMMENT ON COLUMN gata_ingestion_runs.attempts IS
    'Attempts made at current_step. Reset when the step succeeds or the run is retriggered.';
COMMENT ON COLUMN gata_ingestion_runs.locked_by IS
    'Worker id holding the lease while step_status is RUNNING.';
COMMENT ON COLUMN gata_ingestion_runs.lease_expires_at IS
    'When the lease ends. A RUNNING row past this time can be claimed by another worker.';
COMMENT ON COLUMN gata_ingestion_runs.next_attempt_at IS
    'Earliest time a PENDING step may be claimed (retry backoff).';
COMMENT ON COLUMN gata_ingestion_runs.hold_after_step IS
    'Copy of the project''s hold_after_step taken when the run was created. The worker runs no step after this one until the run is released (set to NULL). NULL: no hold.';
COMMENT ON COLUMN gata_ingestion_runs.lane IS
    'Lane (gata.worker.lanes) whose slot the run holds: set when the worker lets the run into the lane''s first step of its step list, cleared when its next step is outside the lane, when it stops at its hold point, when it fails, and when it is refreshed. A run whose next step is a lane step waits until a slot is free. NULL: in no lane.';
COMMENT ON COLUMN gata_ingestion_runs.lane_entered_at IS
    'When the run was let into its lane; NULL when lane is NULL.';
COMMENT ON COLUMN gata_ingestion_runs.object_prefix IS
    'Bucket-relative key prefix for this run''s artifacts.';
COMMENT ON COLUMN gata_ingestion_runs.mineru_task_id IS
    'MinerU task id while parsing, so a restarted worker can resume polling.';
COMMENT ON COLUMN gata_ingestion_runs.mineru_instance IS
    'MinerU base URL the task was submitted to (the router in router mode). All later calls for the task go to this URL.';
COMMENT ON COLUMN gata_ingestion_runs.extraction_profile_id IS
    'Profile version extraction used for this run, recorded when step 400 starts, so the run can be explained and repeated after the document''s or project''s choice changes.';
COMMENT ON COLUMN gata_ingestion_runs.question_profile_id IS
    'Question profile version step 600 used for this run, recorded when the step starts, so every chunk of the run is written for one audience and the run can be explained after the project''s choice changes.';
COMMENT ON COLUMN gata_ingestion_runs.question_settings IS
    'Question settings step 600 resolved for the run (perChunk, perKind, kinds, minTokens), recorded on its first execution and kept through retries and FAILED refreshes so the counts do not change under a run; a STALE or ALL refresh resolves them again. NULL before step 600 has run.';
COMMENT ON COLUMN gata_ingestion_runs.printed_document_id IS
    'The identifier printed in the page header on most pages of the run''s document ("SG818-SZ-MMM-030"), as step 400 read it; NULL when there is none. References from other documents resolve to the document whose active run prints it.';
COMMENT ON COLUMN gata_ingestion_runs.refresh_mode IS
    'Last refresh requested through POST /runs/{id}/refresh: STALE (steps 300 and 320 redo descriptions whose model or prompt version differs from the current ones), ALL (they redo every description written before refresh_requested_at), or FAILED (they keep every description and redo only failed and missing ones). NULL: never refreshed; steps keep every stored description.';
COMMENT ON COLUMN gata_ingestion_runs.refresh_requested_at IS
    'When the last refresh was requested. Descriptions written after it count as fresh, so a retried step does not redo them.';
COMMENT ON COLUMN gata_ingestion_runs.error IS
    'Last error message.';
COMMENT ON COLUMN gata_ingestion_runs.created IS
    'When the run was created.';
COMMENT ON COLUMN gata_ingestion_runs.updated IS
    'When the row was last updated (maintained by trigger).';
COMMENT ON COLUMN gata_ingestion_runs.completed_at IS
    'When the run reached step 1000.';

-- Documents and runs point at each other, so one of the two keys is added after both tables.
-- Deferred so that deleting a document (which cascades to its runs) passes the check at commit.
-- DocumentService ensures the active run belongs to the same document and is completed.
ALTER TABLE gata_documents
    ADD CONSTRAINT gata_documents_active_run_fk
        FOREIGN KEY (active_run_id) REFERENCES gata_ingestion_runs (id)
            DEFERRABLE INITIALLY DEFERRED;

-- ---------------------------------------------------------------------------
-- Step attempts and step results
-- ---------------------------------------------------------------------------

CREATE TABLE gata_ingestion_step_log (
    id                  UUID PRIMARY KEY DEFAULT uuidv7(),
    run_id              UUID NOT NULL
                        REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    step                INTEGER NOT NULL
                        REFERENCES gata_ingestion_steps (id),
    attempt             INTEGER NOT NULL,
    status              VARCHAR(10) NOT NULL,
    outcome             VARCHAR(12),
    worker_id           VARCHAR(200),
    started_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at         TIMESTAMPTZ,
    error               TEXT,
    details             JSONB NOT NULL DEFAULT '{}'::jsonb,
    progress_total      INTEGER,
    progress_done       INTEGER NOT NULL DEFAULT 0,
    progress_failed     INTEGER NOT NULL DEFAULT 0,
    progress_last_item  TEXT,
    progress_updated_at TIMESTAMPTZ,
    CONSTRAINT gata_ingestion_step_log_attempt_ck CHECK (attempt > 0),
    CONSTRAINT gata_ingestion_step_log_status_ck CHECK (status IN ('RUNNING', 'DONE', 'FAILED')),
    CONSTRAINT gata_ingestion_step_log_finished_ck CHECK ((status = 'RUNNING') = (finished_at IS NULL)),
    -- A skipped step is finished, so its attempt is DONE; outcome tells it from a step that ran.
    CONSTRAINT gata_ingestion_step_log_outcome_ck
        CHECK ((outcome IS NULL
                OR outcome IN ('DONE', 'SKIPPED', 'RETRY', 'GAVE_UP', 'FAIL', 'LEASE_LOST', 'INTERRUPTED', 'PAUSED'))
               AND (status = 'RUNNING') = (outcome IS NULL)
               AND (status = 'DONE') = coalesce(outcome IN ('DONE', 'SKIPPED'), false)),
    CONSTRAINT gata_ingestion_step_log_progress_ck
        CHECK (progress_done >= 0 AND progress_failed >= 0 AND progress_failed <= progress_done
               AND (progress_total IS NULL OR progress_total >= 0))
);

CREATE INDEX gata_ingestion_step_log_run_ix
    ON gata_ingestion_step_log (run_id, started_at);

-- Range scans of the metrics endpoints: attempts by start.
CREATE INDEX gata_ingestion_step_log_started_ix
    ON gata_ingestion_step_log (started_at);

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
    'RUNNING, DONE, or FAILED. An attempt whose worker lost its lease is marked FAILED with the error "lease expired". A skipped step''s attempt is DONE with outcome SKIPPED.';
COMMENT ON COLUMN gata_ingestion_step_log.outcome IS
    'How the attempt ended: DONE; SKIPPED (an optional step that did not run; the run went on, see gata_run_step_results); RETRY (temporary problem, the step runs again); GAVE_UP (temporary problem at the last allowed attempt, so the run FAILED); FAIL (permanent problem, the run FAILED); LEASE_LOST (the worker stopped heartbeating or another worker took the run); INTERRUPTED (shutdown; the run was given back); PAUSED (a service the step needs did not answer; it was paused and the run given back without counting the attempt, see gata_service_status). NULL while RUNNING. LEASE_LOST, INTERRUPTED and PAUSED are infrastructure, not problems of the document.';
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
COMMENT ON COLUMN gata_ingestion_step_log.progress_total IS
    'Items this attempt has to process, for example images to describe; NULL for steps that do not report progress.';
COMMENT ON COLUMN gata_ingestion_step_log.progress_done IS
    'Items finished so far in this attempt, failed ones included.';
COMMENT ON COLUMN gata_ingestion_step_log.progress_failed IS
    'Finished items that failed (stored as FAILED and retried by a later attempt).';
COMMENT ON COLUMN gata_ingestion_step_log.progress_last_item IS
    'The item finished last, for example "element 1234, page 217" or "Table 7-83".';
COMMENT ON COLUMN gata_ingestion_step_log.progress_updated_at IS
    'When an item last finished; long silence on a running attempt means a slow or stuck model call.';

CREATE TABLE gata_run_step_results (
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    step             INTEGER NOT NULL
                     REFERENCES gata_ingestion_steps (id),
    status           VARCHAR(10) NOT NULL,
    attempt_id       UUID
                     REFERENCES gata_ingestion_step_log (id) ON DELETE SET NULL,
    items_total      INTEGER,
    items_ok         INTEGER,
    items_failed     INTEGER,
    items_skipped    INTEGER,
    coverage         NUMERIC(5, 4) GENERATED ALWAYS AS (
                         CASE WHEN items_total IS NULL THEN NULL
                              WHEN items_total = items_skipped THEN 1
                              ELSE round(items_ok::numeric / (items_total - items_skipped), 4)
                         END) STORED,
    error            TEXT,
    details          JSONB NOT NULL DEFAULT '{}'::jsonb,
    updated          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_run_step_results_pk PRIMARY KEY (ingestion_run_id, step),
    CONSTRAINT gata_run_step_results_status_ck CHECK (status IN ('DONE', 'PARTIAL', 'SKIPPED', 'FAILED')),
    CONSTRAINT gata_run_step_results_error_ck CHECK ((status = 'DONE') = (error IS NULL)),
    -- Steps without items leave every count NULL; steps with items set all four. num_nulls, because
    -- a comparison with NULL is unknown, which a CHECK lets through.
    CONSTRAINT gata_run_step_results_items_ck
        CHECK (num_nulls(items_total, items_ok, items_failed, items_skipped) IN (0, 4)
               AND (items_total IS NULL
                    OR (items_ok >= 0 AND items_failed >= 0 AND items_skipped >= 0
                        AND items_ok + items_failed + items_skipped <= items_total))),
    CONSTRAINT gata_run_step_results_partial_ck CHECK (status <> 'PARTIAL' OR items_failed > 0),
    CONSTRAINT gata_run_step_results_details_ck CHECK (jsonb_typeof(details) = 'object')
);

-- Runs by step and status, for "which runs are missing questions" and the metrics.
CREATE INDEX gata_run_step_results_status_ix
    ON gata_run_step_results (step, status);

COMMENT ON TABLE gata_run_step_results IS
    'Where each step of a run stands, one row per run and step, with what it produced: the item counts and coverage of a model step. The worker writes the row when it closes the step''s attempt, in the same transaction as the run; a refresh or retrigger from a step deletes the rows of that step and every later one. Attempts stay in gata_ingestion_step_log. A completed run with a PARTIAL or SKIPPED row is complete with gaps.';
COMMENT ON COLUMN gata_run_step_results.ingestion_run_id IS
    'Run the result belongs to.';
COMMENT ON COLUMN gata_run_step_results.step IS
    'Step the result is for.';
COMMENT ON COLUMN gata_run_step_results.status IS
    'DONE (every item succeeded, or a step without items finished), PARTIAL (some items failed and are still failed; the run went on), SKIPPED (an optional step failed because of the document; the run went on), or FAILED (a required step failed, or any step ran out of attempts; the run FAILED).';
COMMENT ON COLUMN gata_run_step_results.attempt_id IS
    'Step log row of the attempt that closed the step; NULL if that row is gone.';
COMMENT ON COLUMN gata_run_step_results.items_total IS
    'Items the step had for this run (images, table pages, tables, chunks), counted over the run, not the attempt; NULL for steps without items.';
COMMENT ON COLUMN gata_run_step_results.items_ok IS
    'Items with a usable result, including results kept from an earlier attempt or reused from an earlier run.';
COMMENT ON COLUMN gata_run_step_results.items_failed IS
    'Items still failed; their model calls are in gata_llm_failures.';
COMMENT ON COLUMN gata_run_step_results.items_skipped IS
    'Items left out on purpose (too small an image, too short a chunk, a kind not selected); not a gap.';
COMMENT ON COLUMN gata_run_step_results.coverage IS
    'items_ok / (items_total - items_skipped), to 4 decimals: the share of the items the step meant to process that it did. 1 when it had nothing to process; NULL for steps without items.';
COMMENT ON COLUMN gata_run_step_results.error IS
    'Why the step was SKIPPED or FAILED, or the first item error of a PARTIAL step; NULL for DONE.';
COMMENT ON COLUMN gata_run_step_results.details IS
    'Step-specific counts and settings as a JSON object, as in the attempt''s details.';
COMMENT ON COLUMN gata_run_step_results.updated IS
    'When the row was last written.';

-- ---------------------------------------------------------------------------
-- Paused services
-- ---------------------------------------------------------------------------

CREATE TABLE gata_service_status (
    service        VARCHAR(20) PRIMARY KEY,
    paused_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_error     TEXT NOT NULL,
    next_probe_at  TIMESTAMPTZ NOT NULL,
    probe_failures INTEGER NOT NULL DEFAULT 0,
    CONSTRAINT gata_service_status_service_ck CHECK (service IN ('MINERU', 'CHAT', 'VISION', 'EMBEDDING')),
    CONSTRAINT gata_service_status_failures_ck CHECK (probe_failures >= 0)
);

COMMENT ON TABLE gata_service_status IS
    'Services the pipeline found unreachable. A row means paused: the worker claims no step that needs the service, and the runs that found it down wait without using attempts. A probe that gets an answer deletes the row and the runs go on. Shared by every instance.';
COMMENT ON COLUMN gata_service_status.service IS
    'MINERU (step 200), VISION (300, 310), CHAT (320, 500, 600), or EMBEDDING (700). Services on the same server are paused together.';
COMMENT ON COLUMN gata_service_status.paused_at IS
    'When the first step found the service down; kept while it stays down, for how long it was out.';
COMMENT ON COLUMN gata_service_status.last_error IS
    'The latest error: from the step that paused the service, then from each failed probe.';
COMMENT ON COLUMN gata_service_status.next_probe_at IS
    'When the service is probed next. A worker moves it ahead before probing, so two instances do not probe at once; the runs it paused wait until then.';
COMMENT ON COLUMN gata_service_status.probe_failures IS
    'Probes that failed since the pause; the wait before the next one doubles with each, up to gata.worker.services.probe-max-interval.';

CREATE TABLE gata_service_pauses (
    id             UUID PRIMARY KEY DEFAULT uuidv7(),
    service        VARCHAR(20) NOT NULL,
    paused_at      TIMESTAMPTZ NOT NULL,
    resumed_at     TIMESTAMPTZ NOT NULL,
    probe_failures INTEGER NOT NULL,
    last_error     TEXT NOT NULL,
    CONSTRAINT gata_service_pauses_service_ck CHECK (service IN ('MINERU', 'CHAT', 'VISION', 'EMBEDDING')),
    CONSTRAINT gata_service_pauses_period_ck CHECK (resumed_at >= paused_at)
);

-- Range scans of the outage report: pauses that ended in or after a period.
CREATE INDEX gata_service_pauses_resumed_ix
    ON gata_service_pauses (resumed_at);

COMMENT ON TABLE gata_service_pauses IS
    'Finished service pauses, one row per pause, written when a probe or POST /services/{service}/resume finds the service back. A pause still going on is in gata_service_status. Read by GET /services/outages.';
COMMENT ON COLUMN gata_service_pauses.id IS
    'Pause id (UUIDv7).';
COMMENT ON COLUMN gata_service_pauses.service IS
    'MINERU, CHAT, VISION, or EMBEDDING.';
COMMENT ON COLUMN gata_service_pauses.paused_at IS
    'When the first step found the service down.';
COMMENT ON COLUMN gata_service_pauses.resumed_at IS
    'When the service answered again and its steps went on.';
COMMENT ON COLUMN gata_service_pauses.probe_failures IS
    'Probes that failed during the pause.';
COMMENT ON COLUMN gata_service_pauses.last_error IS
    'The last error before the service came back: from the step that paused it, or from the last failed probe.';
