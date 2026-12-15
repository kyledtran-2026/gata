-- GATA releases: the manifest and its signature exactly as written to the package, so the sync API
-- can serve them for checking before a download. gata_releases.manifest is JSONB, which Postgres
-- reformats; a signature only verifies against the original bytes.
-- Idempotent: can be run again without errors or duplicates.

ALTER TABLE gata_releases ADD COLUMN IF NOT EXISTS manifest_bytes BYTEA;
ALTER TABLE gata_releases ADD COLUMN IF NOT EXISTS manifest_signature BYTEA;

ALTER TABLE gata_releases DROP CONSTRAINT IF EXISTS gata_releases_manifest_bytes_ck;
ALTER TABLE gata_releases ADD CONSTRAINT gata_releases_manifest_bytes_ck
    CHECK ((manifest IS NULL) = (manifest_bytes IS NULL)
           AND (manifest_signature IS NULL OR manifest_bytes IS NOT NULL));

COMMENT ON COLUMN gata_releases.manifest_bytes IS
    'manifest.json exactly as written to the package: what the signature signs and what GET .../manifest serves. Set with manifest.';
COMMENT ON COLUMN gata_releases.manifest_signature IS
    'manifest.sig exactly as written to the package; NULL for an unsigned release.';
