-- GATA schema 9/10: what leaves GATA-IN. Releases (versioned snapshots of a project that GATA-CHAT
-- loads, claude/release-format.md) and the runs they pin, the evaluation set each project's releases
-- carry, the per-project keys that open the sync API, the feedback GATA-CHAT sends back, and export
-- jobs.

-- ---------------------------------------------------------------------------
-- Releases
-- ---------------------------------------------------------------------------

CREATE TABLE gata_releases (
    id                 UUID PRIMARY KEY DEFAULT uuidv7(),
    project_id         UUID NOT NULL
                       REFERENCES gata_projects (id) ON DELETE CASCADE,
    sequence           INTEGER NOT NULL,
    name               VARCHAR(300) NOT NULL,
    channel            VARCHAR(12) NOT NULL,
    status             VARCHAR(10) NOT NULL DEFAULT 'BUILDING',
    complete           BOOLEAN,
    space_id           SMALLINT
                       REFERENCES gata_embedding_spaces (id) ON DELETE SET NULL,
    space_fingerprint  CHAR(64) NOT NULL,
    build_version      VARCHAR(64) NOT NULL,
    worker_id          VARCHAR(200) NOT NULL,
    settings           JSONB NOT NULL DEFAULT '{}'::jsonb,
    manifest           JSONB,
    manifest_bytes     BYTEA,
    manifest_signature BYTEA,
    package_key        VARCHAR(1024),
    package_size       BIGINT,
    package_sha256     CHAR(64),
    key_id             CHAR(16),
    error              TEXT,
    created            TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated            TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at        TIMESTAMPTZ,
    published_at       TIMESTAMPTZ,
    retired_at         TIMESTAMPTZ,
    CONSTRAINT gata_releases_sequence_uk UNIQUE (project_id, sequence),
    CONSTRAINT gata_releases_sequence_ck CHECK (sequence > 0),
    CONSTRAINT gata_releases_name_ck
        CHECK (name ~ '^[a-z0-9][a-z0-9._-]*/[a-z0-9][a-z0-9._-]*/r[1-9][0-9]*$' AND name LIKE '%/r' || sequence),
    CONSTRAINT gata_releases_channel_ck CHECK (channel IN ('QA', 'VALIDATION', 'PRODUCTION')),
    CONSTRAINT gata_releases_status_ck CHECK (status IN ('BUILDING', 'BUILT', 'PUBLISHED', 'RETIRED', 'FAILED')),
    CONSTRAINT gata_releases_fingerprint_ck CHECK (space_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT gata_releases_settings_ck CHECK (jsonb_typeof(settings) = 'object'),
    CONSTRAINT gata_releases_finished_ck CHECK ((status = 'BUILDING') = (finished_at IS NULL)),
    CONSTRAINT gata_releases_failed_ck CHECK (status <> 'FAILED' OR error IS NOT NULL),
    -- A release that was built has its manifest, completeness, and package for as long as it is served.
    CONSTRAINT gata_releases_built_ck CHECK (status NOT IN ('BUILT', 'PUBLISHED', 'RETIRED')
        OR (manifest IS NOT NULL AND complete IS NOT NULL)),
    CONSTRAINT gata_releases_package_ck CHECK (status NOT IN ('BUILT', 'PUBLISHED')
        OR (package_key IS NOT NULL AND package_size IS NOT NULL AND package_sha256 IS NOT NULL)),
    CONSTRAINT gata_releases_package_sha_ck CHECK (package_sha256 IS NULL OR package_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT gata_releases_package_size_ck CHECK (package_size IS NULL OR package_size > 0),
    CONSTRAINT gata_releases_key_id_ck CHECK (key_id IS NULL OR key_id ~ '^[0-9a-f]{16}$'),
    CONSTRAINT gata_releases_production_ck CHECK (channel <> 'PRODUCTION' OR complete IS DISTINCT FROM false),
    CONSTRAINT gata_releases_published_ck CHECK (status <> 'PUBLISHED' OR published_at IS NOT NULL),
    CONSTRAINT gata_releases_retired_ck CHECK ((status = 'RETIRED') = (retired_at IS NOT NULL)),
    CONSTRAINT gata_releases_manifest_bytes_ck
        CHECK ((manifest IS NULL) = (manifest_bytes IS NULL)
               AND (manifest_signature IS NULL OR manifest_bytes IS NOT NULL))
);

-- One build per project at a time: a second concurrent build is a constraint error, not a race.
CREATE UNIQUE INDEX gata_releases_building_uk
    ON gata_releases (project_id)
    WHERE status = 'BUILDING';

-- What the sync API lists: a project's published releases by sequence.
CREATE INDEX gata_releases_published_ix
    ON gata_releases (project_id, sequence)
    WHERE status = 'PUBLISHED';

CREATE TRIGGER gata_releases_updated
    BEFORE UPDATE ON gata_releases
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_releases IS
    'Releases: versioned, self-contained snapshots of one project in one embedding space, built as a package (claude/release-format.md) that GATA-CHAT loads. A release is immutable once BUILT; publishing makes it visible to the sync API, retiring withdraws it and ends its pin on runs.';
COMMENT ON COLUMN gata_releases.id IS
    'Release id (UUIDv7), the releaseId of the manifest and of feedback records.';
COMMENT ON COLUMN gata_releases.project_id IS
    'Project released.';
COMMENT ON COLUMN gata_releases.sequence IS
    'Release number within the project, from 1, never reused: the next number is one above the highest row, deleted releases included.';
COMMENT ON COLUMN gata_releases.name IS
    'Name people use: <customer object_name>/<project object_name>/r<sequence>, for example acme-1a2b3c4d/manuals-5e6f7a8b/r14.';
COMMENT ON COLUMN gata_releases.channel IS
    'QA, VALIDATION, or PRODUCTION: which GATA-CHAT installs may load it. A PRODUCTION release is always complete.';
COMMENT ON COLUMN gata_releases.status IS
    'BUILDING (package being written); BUILT (package stored, not yet offered); PUBLISHED (listed by the sync API); RETIRED (withdrawn: not listed, runs no longer pinned); FAILED (build failed; see error, no package kept).';
COMMENT ON COLUMN gata_releases.complete IS
    'True when no ACTIVE document of the project was left out; NULL while BUILDING and when FAILED before selection.';
COMMENT ON COLUMN gata_releases.space_id IS
    'Embedding space the vectors are in; NULL once that space is deleted. The release stays loadable: the package carries the space''s identity.';
COMMENT ON COLUMN gata_releases.space_fingerprint IS
    'Fingerprint of the release''s embedding space, kept when the space row is deleted. Feedback records must name it.';
COMMENT ON COLUMN gata_releases.build_version IS
    'GATA build that built the release (the manifest''s producer.build).';
COMMENT ON COLUMN gata_releases.worker_id IS
    'Instance that built (or is building) the release. A BUILDING row of an instance that stopped is closed as FAILED when that instance starts again.';
COMMENT ON COLUMN gata_releases.settings IS
    'Build settings in effect, as a JSON object (image max edge and quality), so a release can be explained after the configuration changed.';
COMMENT ON COLUMN gata_releases.manifest IS
    'The package''s manifest.json as written; NULL until BUILT. The API reads counts, exclusions, and evaluation from it.';
COMMENT ON COLUMN gata_releases.manifest_bytes IS
    'manifest.json exactly as written to the package: what the signature signs and what GET .../manifest serves. Set with manifest.';
COMMENT ON COLUMN gata_releases.manifest_signature IS
    'manifest.sig exactly as written to the package; NULL for an unsigned release.';
COMMENT ON COLUMN gata_releases.package_key IS
    'Bucket-relative object key of the package: releases/<customer>/<project>/r<sequence>/<file name>.';
COMMENT ON COLUMN gata_releases.package_size IS
    'Package size in bytes.';
COMMENT ON COLUMN gata_releases.package_sha256 IS
    'SHA-256 of the package file: the ETag of downloads and the hash the sync client checks.';
COMMENT ON COLUMN gata_releases.key_id IS
    'Id of the key that signed the manifest; NULL for an unsigned release.';
COMMENT ON COLUMN gata_releases.error IS
    'Why a FAILED build failed, including the required documents that blocked it.';
COMMENT ON COLUMN gata_releases.created IS
    'When the build started.';
COMMENT ON COLUMN gata_releases.updated IS
    'When the row was last updated (maintained by trigger).';
COMMENT ON COLUMN gata_releases.finished_at IS
    'When the build ended (BUILT or FAILED); NULL while BUILDING.';
COMMENT ON COLUMN gata_releases.published_at IS
    'When the release was published; kept after it is retired.';
COMMENT ON COLUMN gata_releases.retired_at IS
    'When the release was retired; NULL unless RETIRED.';

CREATE TABLE gata_release_documents (
    release_id       UUID NOT NULL
                     REFERENCES gata_releases (id) ON DELETE CASCADE,
    document_id      UUID NOT NULL
                     REFERENCES gata_documents (id) ON DELETE CASCADE,
    included         BOOLEAN NOT NULL,
    required         BOOLEAN NOT NULL,
    exclusion_reason VARCHAR(20),
    version_id       UUID,
    version_no       INTEGER,
    run_id           UUID,
    PRIMARY KEY (release_id, document_id),
    CONSTRAINT gata_release_documents_reason_ck CHECK (
        (included AND exclusion_reason IS NULL)
        OR (NOT included AND exclusion_reason IN ('NO_ACTIVE_RUN', 'NOT_EMBEDDED', 'QUESTIONS_MISSING'))),
    CONSTRAINT gata_release_documents_run_ck CHECK (
        NOT included OR (version_id IS NOT NULL AND version_no > 0 AND run_id IS NOT NULL))
);

-- The pin trigger looks up a run being deleted.
CREATE INDEX gata_release_documents_run_ix
    ON gata_release_documents (run_id)
    WHERE included;

COMMENT ON TABLE gata_release_documents IS
    'Every ACTIVE document a release considered: included with the version and run released, or excluded with the reason. The record of what a release holds, kept after it is retired, and the pin that keeps released runs from being deleted while the release is live.';
COMMENT ON COLUMN gata_release_documents.release_id IS
    'Release.';
COMMENT ON COLUMN gata_release_documents.document_id IS
    'Document considered.';
COMMENT ON COLUMN gata_release_documents.included IS
    'True when the document is in the package.';
COMMENT ON COLUMN gata_release_documents.required IS
    'gata_documents.release_required when the release was built.';
COMMENT ON COLUMN gata_release_documents.exclusion_reason IS
    'Why an excluded document was left out: NO_ACTIVE_RUN, NOT_EMBEDDED, or QUESTIONS_MISSING; NULL when included.';
COMMENT ON COLUMN gata_release_documents.version_id IS
    'Released version. No foreign key: the history of a retired release outlives the versions it named.';
COMMENT ON COLUMN gata_release_documents.version_no IS
    'Released version number, the documentVersion of the chunks'' stable keys.';
COMMENT ON COLUMN gata_release_documents.run_id IS
    'Released run, whose chunks are in the package. No foreign key, for the same reason; the trigger on gata_ingestion_runs keeps it from being deleted while the release is not RETIRED.';

CREATE FUNCTION gata_ingestion_runs_pinned() RETURNS trigger
LANGUAGE plpgsql AS $fn$
DECLARE
    release_name TEXT;
BEGIN
    SELECT r.name INTO release_name
    FROM gata_release_documents rd
    JOIN gata_releases r ON r.id = rd.release_id
    WHERE rd.run_id = OLD.id
      AND rd.included
      AND r.status IN ('BUILDING', 'BUILT', 'PUBLISHED')
    LIMIT 1;
    IF release_name IS NOT NULL THEN
        RAISE EXCEPTION 'Run % is in release %, which is not retired; retire the release before deleting the run',
            OLD.id, release_name
            USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN OLD;
END;
$fn$;

COMMENT ON FUNCTION gata_ingestion_runs_pinned() IS
    'Trigger function that refuses to delete a run a live release (BUILDING, BUILT, or PUBLISHED) includes, so every chunk key in feedback about that release still resolves. A foreign key cannot express this: a retired release keeps its document list but must stop blocking deletion. It guards the deletion of runs (cleanup, purging old versions); deleting a whole project removes its releases and feedback with it, so nothing is left to resolve.';

CREATE TRIGGER gata_ingestion_runs_pinned
    BEFORE DELETE ON gata_ingestion_runs
    FOR EACH ROW EXECUTE FUNCTION gata_ingestion_runs_pinned();

-- ---------------------------------------------------------------------------
-- Evaluation sets
-- ---------------------------------------------------------------------------

CREATE TABLE gata_evaluation_sets (
    project_id   UUID PRIMARY KEY
                 REFERENCES gata_projects (id) ON DELETE CASCADE,
    question_set JSONB NOT NULL,
    questions    INTEGER NOT NULL,
    created      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_evaluation_sets_shape_ck CHECK (
        jsonb_typeof(question_set) = 'object'
        AND jsonb_typeof(question_set -> 'questions') = 'array'
        AND jsonb_array_length(question_set -> 'questions') = questions),
    CONSTRAINT gata_evaluation_sets_questions_ck CHECK (questions > 0)
);

CREATE TRIGGER gata_evaluation_sets_updated
    BEFORE UPDATE ON gata_evaluation_sets
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_evaluation_sets IS
    'The evaluation set of a project, one per project: the questions every release of the project carries, with the scores GATA-IN''s search reached on them as the baseline GATA-CHAT compares its own retrieval with.';
COMMENT ON COLUMN gata_evaluation_sets.project_id IS
    'Project the set belongs to.';
COMMENT ON COLUMN gata_evaluation_sets.question_set IS
    'The set in the form POST /api/v1/search/evaluate takes (JSON object with questions, and optional k, modes, questionWeights, maxQuestions); its projects field is ignored, the set always runs against its own project.';
COMMENT ON COLUMN gata_evaluation_sets.questions IS
    'Questions in the set, checked against the JSON.';
COMMENT ON COLUMN gata_evaluation_sets.created IS
    'When the set was first stored.';
COMMENT ON COLUMN gata_evaluation_sets.updated IS
    'When the set was last replaced (maintained by trigger).';

-- ---------------------------------------------------------------------------
-- Sync keys
-- ---------------------------------------------------------------------------

CREATE TABLE gata_sync_keys (
    id           UUID PRIMARY KEY DEFAULT uuidv7(),
    project_id   UUID NOT NULL
                 REFERENCES gata_projects (id) ON DELETE CASCADE,
    label        VARCHAR(200) NOT NULL,
    key_sha256   CHAR(64) NOT NULL,
    key_prefix   VARCHAR(12) NOT NULL,
    created      TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_used_at TIMESTAMPTZ,
    revoked_at   TIMESTAMPTZ,
    CONSTRAINT gata_sync_keys_sha_uk UNIQUE (key_sha256),
    CONSTRAINT gata_sync_keys_sha_ck CHECK (key_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT gata_sync_keys_prefix_ck CHECK (key_prefix ~ '^gsk_[A-Za-z0-9_-]{4}$'),
    CONSTRAINT gata_sync_keys_label_ck CHECK (btrim(label) <> ''),
    CONSTRAINT gata_sync_keys_revoked_ck CHECK (revoked_at IS NULL OR revoked_at >= created)
);

CREATE INDEX gata_sync_keys_active_ix
    ON gata_sync_keys (project_id)
    WHERE revoked_at IS NULL;

COMMENT ON TABLE gata_sync_keys IS
    'Keys that open a project''s sync API: listing and downloading its published releases, and sending its feedback. Only the SHA-256 of a key is stored; the key is shown once, when it is created. A project has at most two active keys, so one can replace the other without a gap (checked by SyncKeyService under a lock on the project row).';
COMMENT ON COLUMN gata_sync_keys.id IS
    'Key id (UUIDv7); names the key in lists and in gata_feedback_imports, never the secret.';
COMMENT ON COLUMN gata_sync_keys.project_id IS
    'The only project the key opens.';
COMMENT ON COLUMN gata_sync_keys.label IS
    'Where the key is used, for example "Site 7 on-prem".';
COMMENT ON COLUMN gata_sync_keys.key_sha256 IS
    'SHA-256 of the whole key text (gsk_ and its base64url part). A request''s bearer token is hashed and looked up here. A key is 256 random bits, so a fast hash is enough: there is nothing to guess.';
COMMENT ON COLUMN gata_sync_keys.key_prefix IS
    'First 8 characters of the key (gsk_ and 4 more), to tell keys apart in lists and logs.';
COMMENT ON COLUMN gata_sync_keys.created IS
    'When the key was created.';
COMMENT ON COLUMN gata_sync_keys.last_used_at IS
    'Last request with the key, recorded at most once per gata.sync.last-used-resolution so polling does not write on every request; NULL if never used.';
COMMENT ON COLUMN gata_sync_keys.revoked_at IS
    'When the key was revoked; NULL while active. A revoked key is refused with 401.';

-- ---------------------------------------------------------------------------
-- Feedback
-- ---------------------------------------------------------------------------

CREATE TABLE gata_feedback_imports (
    bundle_id      UUID PRIMARY KEY,
    project_id     UUID NOT NULL
                   REFERENCES gata_projects (id) ON DELETE CASCADE,
    application    VARCHAR(100) NOT NULL,
    build_version  VARCHAR(64) NOT NULL,
    install_id     VARCHAR(200) NOT NULL,
    arrived_via    VARCHAR(10) NOT NULL,
    sync_key_id    UUID
                   REFERENCES gata_sync_keys (id) ON DELETE SET NULL,
    signed_key_id  CHAR(16),
    bundle_created TIMESTAMPTZ NOT NULL,
    records        INTEGER NOT NULL,
    new_records    INTEGER NOT NULL,
    imported_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_feedback_imports_via_ck CHECK (arrived_via IN ('SIDELOAD', 'SYNC')),
    CONSTRAINT gata_feedback_imports_key_ck CHECK (arrived_via = 'SYNC' OR sync_key_id IS NULL),
    CONSTRAINT gata_feedback_imports_signed_ck CHECK (signed_key_id IS NULL OR signed_key_id ~ '^[0-9a-f]{16}$'),
    CONSTRAINT gata_feedback_imports_counts_ck CHECK (records >= 0 AND new_records BETWEEN 0 AND records)
);

COMMENT ON TABLE gata_feedback_imports IS
    'Feedback bundles imported, one row per bundle (its first import). Importing the same bundle again adds nothing and keeps this row.';
COMMENT ON COLUMN gata_feedback_imports.bundle_id IS
    'The bundle''s bundleId.';
COMMENT ON COLUMN gata_feedback_imports.project_id IS
    'Project whose releases the feedback is about.';
COMMENT ON COLUMN gata_feedback_imports.application IS
    'GATA-CHAT flavor that wrote the bundle (producer.application).';
COMMENT ON COLUMN gata_feedback_imports.build_version IS
    'Its build (producer.build).';
COMMENT ON COLUMN gata_feedback_imports.install_id IS
    'GATA-CHAT''s id of the install (producer.installId): tells sites apart without naming users.';
COMMENT ON COLUMN gata_feedback_imports.arrived_via IS
    'SIDELOAD (POST /api/v1/feedback with the administrative key) or SYNC (the sync API).';
COMMENT ON COLUMN gata_feedback_imports.sync_key_id IS
    'Sync key the bundle came with; NULL for SIDELOAD.';
COMMENT ON COLUMN gata_feedback_imports.signed_key_id IS
    'Key that signed the bundle''s manifest; NULL for an unsigned bundle.';
COMMENT ON COLUMN gata_feedback_imports.bundle_created IS
    'When GATA-CHAT wrote the bundle (createdAt).';
COMMENT ON COLUMN gata_feedback_imports.records IS
    'Records in the bundle.';
COMMENT ON COLUMN gata_feedback_imports.new_records IS
    'Records the first import added; the others were already imported from another bundle.';
COMMENT ON COLUMN gata_feedback_imports.imported_at IS
    'When the bundle was first imported.';

CREATE TABLE gata_feedback (
    feedback_id       UUID PRIMARY KEY,
    bundle_id         UUID NOT NULL
                      REFERENCES gata_feedback_imports (bundle_id) ON DELETE CASCADE,
    release_id        UUID NOT NULL
                      REFERENCES gata_releases (id) ON DELETE CASCADE,
    project_id        UUID NOT NULL
                      REFERENCES gata_projects (id) ON DELETE CASCADE,
    space_fingerprint CHAR(64) NOT NULL,
    query_hash        CHAR(64) NOT NULL,
    asked_at          TIMESTAMPTZ NOT NULL,
    rated_at          TIMESTAMPTZ,
    query             TEXT NOT NULL,
    search            JSONB NOT NULL,
    answer            TEXT,
    answer_model      VARCHAR(200),
    rating            SMALLINT,
    comment           TEXT,
    user_ref          VARCHAR(200),
    results           JSONB NOT NULL DEFAULT '[]'::jsonb,
    CONSTRAINT gata_feedback_hashes_ck CHECK (space_fingerprint ~ '^[0-9a-f]{64}$' AND query_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT gata_feedback_rated_ck CHECK (rated_at IS NOT NULL OR (rating IS NULL AND comment IS NULL)),
    CONSTRAINT gata_feedback_rated_after_ck CHECK (rated_at IS NULL OR rated_at >= asked_at),
    CONSTRAINT gata_feedback_search_ck CHECK (jsonb_typeof(search) = 'object'),
    CONSTRAINT gata_feedback_results_ck CHECK (jsonb_typeof(results) = 'array')
);

CREATE INDEX gata_feedback_release_ix
    ON gata_feedback (release_id);

CREATE INDEX gata_feedback_project_ix
    ON gata_feedback (project_id, asked_at DESC);

COMMENT ON TABLE gata_feedback IS
    'Feedback records: one answered query from GATA-CHAT and what its user thought of it. Keyed by feedbackId, so a record sent in two bundles is stored once. Low ratings with judged results become evaluation questions.';
COMMENT ON COLUMN gata_feedback.feedback_id IS
    'The record''s feedbackId (UUIDv7, chosen by GATA-CHAT).';
COMMENT ON COLUMN gata_feedback.bundle_id IS
    'Bundle the record first arrived in.';
COMMENT ON COLUMN gata_feedback.release_id IS
    'Release the answer was made from.';
COMMENT ON COLUMN gata_feedback.project_id IS
    'The release''s project, copied for queries by project.';
COMMENT ON COLUMN gata_feedback.space_fingerprint IS
    'Embedding space the query vector was made in; the release''s space.';
COMMENT ON COLUMN gata_feedback.query_hash IS
    'QuerySpec.sha256() of the query format GATA-CHAT used.';
COMMENT ON COLUMN gata_feedback.asked_at IS
    'When the question was asked.';
COMMENT ON COLUMN gata_feedback.rated_at IS
    'When the user rated, commented, or judged a result; NULL when the query was never rated.';
COMMENT ON COLUMN gata_feedback.query IS
    'The question as typed.';
COMMENT ON COLUMN gata_feedback.search IS
    'Retrieval settings: mode, questionWeight, maxQuestions, k.';
COMMENT ON COLUMN gata_feedback.answer IS
    'The answer that was rated.';
COMMENT ON COLUMN gata_feedback.answer_model IS
    'Model that wrote the answer, as GATA-CHAT names it.';
COMMENT ON COLUMN gata_feedback.rating IS
    'Rating within the release''s scale (manifest feedback.ratingMin..ratingMax); NULL when not rated.';
COMMENT ON COLUMN gata_feedback.comment IS
    'The user''s comment; NULL when none.';
COMMENT ON COLUMN gata_feedback.user_ref IS
    'Pseudonymous user id chosen by GATA-CHAT; never a name or an address. NULL when GATA-CHAT sends none.';
COMMENT ON COLUMN gata_feedback.results IS
    'The chunks shown, as the record''s results array: chunk id, stable key (documentId, documentVersion, ordinal), embedSha256, rank, score, lists, cited, relevant.';

-- ---------------------------------------------------------------------------
-- Export jobs
-- ---------------------------------------------------------------------------

CREATE TABLE gata_export_jobs (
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
        OR (scope = 'PROJECT' AND project_id IS NOT NULL)),
    CONSTRAINT gata_export_jobs_status_ck CHECK (status IN ('PENDING', 'RUNNING', 'DONE', 'FAILED'))
);

CREATE INDEX gata_export_jobs_open_ix
    ON gata_export_jobs (created)
    WHERE status IN ('PENDING', 'RUNNING');

CREATE TRIGGER gata_export_jobs_updated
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
