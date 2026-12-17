-- The log of release loads: what was tried, how far it came, and why it failed.
-- Idempotent: can be run again without errors.

CREATE TABLE IF NOT EXISTS catalog.release_loads (
    id             UUID PRIMARY KEY,
    file_name      TEXT NOT NULL,
    package_sha256 TEXT NOT NULL,
    project_id     UUID NOT NULL,
    release_id     UUID NOT NULL,
    release_name   TEXT NOT NULL,
    status         TEXT NOT NULL,
    step           TEXT,
    failure        TEXT,
    message        TEXT,
    key_id         TEXT,
    evaluation     JSONB,
    started        TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    finished       TIMESTAMPTZ,
    CONSTRAINT release_loads_status_ck CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'INTERRUPTED')),
    CONSTRAINT release_loads_finished_ck CHECK ((status IN ('QUEUED', 'RUNNING')) = (finished IS NULL)),
    CONSTRAINT release_loads_failure_ck CHECK ((status = 'FAILED') = (failure IS NOT NULL))
);

-- The list, newest first
CREATE INDEX IF NOT EXISTS release_loads_started_ix ON catalog.release_loads (started DESC);
-- "Has this package been loaded before?"
CREATE INDEX IF NOT EXISTS release_loads_package_ix ON catalog.release_loads (package_sha256);

COMMENT ON TABLE catalog.release_loads IS
    'One row per attempt to load a package. Rows stay when the release is removed, so there are no foreign keys.';
COMMENT ON COLUMN catalog.release_loads.id IS 'Id of the attempt.';
COMMENT ON COLUMN catalog.release_loads.file_name IS 'Name of the package file.';
COMMENT ON COLUMN catalog.release_loads.package_sha256 IS 'SHA-256 of the package file.';
COMMENT ON COLUMN catalog.release_loads.project_id IS 'Project the manifest names. Not verified when the signature check failed.';
COMMENT ON COLUMN catalog.release_loads.release_id IS 'Release id in the manifest. Not verified when the signature check failed.';
COMMENT ON COLUMN catalog.release_loads.release_name IS 'Release name in the manifest: customer/project/rN.';
COMMENT ON COLUMN catalog.release_loads.status IS
    'QUEUED (waits for another load), RUNNING, SUCCEEDED (the release became active), FAILED, or INTERRUPTED (the application stopped before the load ended).';
COMMENT ON COLUMN catalog.release_loads.step IS 'The step that runs, or the last one that started. NULL before the first step.';
COMMENT ON COLUMN catalog.release_loads.failure IS 'Reason of a FAILED load, a LoadFailure value.';
COMMENT ON COLUMN catalog.release_loads.message IS 'The failure in words, for an administrator.';
COMMENT ON COLUMN catalog.release_loads.key_id IS 'Key that signed the release. NULL when it is unsigned or was not loaded.';
COMMENT ON COLUMN catalog.release_loads.evaluation IS
    'Scores of the evaluation set on this install beside the release''s baseline. NULL when the release has no evaluation set or was not loaded.';
COMMENT ON COLUMN catalog.release_loads.started IS 'When the package was taken for loading.';
COMMENT ON COLUMN catalog.release_loads.finished IS 'When it ended; for INTERRUPTED, when the application started again.';
