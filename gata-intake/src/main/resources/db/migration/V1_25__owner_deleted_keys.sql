-- Keys end with their owner: deleting a customer or project revokes its API keys and sync keys with
-- reason OWNER_DELETED. This adds the reason and revokes the keys of owners deleted before it, whose
-- sync keys still opened the sync API. Idempotent: a second run finds no key left to revoke.

ALTER TABLE gata_api_keys DROP CONSTRAINT IF EXISTS gata_api_keys_reason_ck;
ALTER TABLE gata_api_keys ADD CONSTRAINT gata_api_keys_reason_ck
    CHECK (revoke_reason IS NULL OR revoke_reason IN ('COMPROMISED', 'ROTATED', 'NOT_NEEDED', 'OWNER_DELETED'));

WITH k AS (
    UPDATE gata_api_keys a
    SET revoked_at = now(), revoked_by = 'migration V1_25', revoke_reason = 'OWNER_DELETED'
    WHERE a.revoked_at IS NULL
      AND (EXISTS (SELECT 1 FROM gata_customers c WHERE c.id = a.customer_id AND c.deleted_at IS NOT NULL)
           OR EXISTS (SELECT 1 FROM gata_projects p WHERE p.id = a.project_id AND p.deleted_at IS NOT NULL))
    RETURNING a.id, a.customer_id
)
INSERT INTO gata_api_key_events (key_id, key_ref, customer_id, event, actor, details)
SELECT k.id, k.id::text, k.customer_id, 'REVOKED', 'migration V1_25',
       jsonb_build_object('reason', 'OWNER_DELETED')
FROM k;

UPDATE gata_sync_keys s
SET revoked_at = now()
FROM gata_projects p
JOIN gata_customers c ON c.id = p.customer_id
WHERE p.id = s.project_id
  AND s.revoked_at IS NULL
  AND (p.deleted_at IS NOT NULL OR c.deleted_at IS NOT NULL);

COMMENT ON COLUMN gata_api_keys.customer_id IS
    'Customer the key belongs to. Soft deleting the customer revokes its keys (OWNER_DELETED); purging it deletes them with their events.';
COMMENT ON COLUMN gata_api_keys.project_id IS
    'Project of a PROJECT key; NULL for a CUSTOMER key. Must belong to customer_id (checked by trigger). Soft deleting the project revokes its keys (OWNER_DELETED).';
COMMENT ON COLUMN gata_api_keys.revoked_by IS
    'Key that revoked it, as for created_by; for OWNER_DELETED, the key that deleted the owner, or the migration that revoked keys of owners already deleted.';
COMMENT ON COLUMN gata_api_keys.revoke_reason IS
    'COMPROMISED, ROTATED, NOT_NEEDED, or OWNER_DELETED (its customer or project was deleted; never given by a revoke request).';
COMMENT ON COLUMN gata_sync_keys.revoked_at IS
    'When the key was revoked, by request or because its project or customer was deleted; NULL while active. A revoked key is refused with 401.';
