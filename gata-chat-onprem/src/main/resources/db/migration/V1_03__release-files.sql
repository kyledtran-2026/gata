-- Which release uses which image, source or page file. The files are in the object store, named by
-- their SHA-256 and stored once, so this table says when one is no longer needed, and which object a
-- package path in a release's records means.
-- Idempotent: can be run again without errors.

CREATE TABLE IF NOT EXISTS catalog.release_files (
    release_id UUID NOT NULL REFERENCES catalog.releases (id) ON DELETE CASCADE,
    path       TEXT NOT NULL,
    sha256     TEXT NOT NULL,
    size       BIGINT NOT NULL,
    CONSTRAINT release_files_pk PRIMARY KEY (release_id, path),
    CONSTRAINT release_files_sha256_ck CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT release_files_size_ck CHECK (size >= 0)
);

-- "Does another release use this file?" when a release is removed
CREATE INDEX IF NOT EXISTS release_files_sha256_ix ON catalog.release_files (sha256);

COMMENT ON TABLE catalog.release_files IS
    'Image, source and page files of every loaded release. Rows go with their release.';
COMMENT ON COLUMN catalog.release_files.release_id IS 'The release that uses the file.';
COMMENT ON COLUMN catalog.release_files.path IS 'Path in the package, as the release''s records name the file.';
COMMENT ON COLUMN catalog.release_files.sha256 IS 'SHA-256 of the content: the file''s name in the object store.';
COMMENT ON COLUMN catalog.release_files.size IS 'Size in bytes.';
