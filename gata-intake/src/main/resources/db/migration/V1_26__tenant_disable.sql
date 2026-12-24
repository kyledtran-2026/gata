-- Disabling a customer or project: who disabled it, when and why. Its keys are refused and nothing
-- below it can be changed until it is enabled, which clears the columns. Idempotent.

ALTER TABLE gata_customers ADD COLUMN IF NOT EXISTS disabled_at TIMESTAMPTZ;
ALTER TABLE gata_customers ADD COLUMN IF NOT EXISTS disabled_by VARCHAR(100);
ALTER TABLE gata_customers ADD COLUMN IF NOT EXISTS disabled_note VARCHAR(2000);
ALTER TABLE gata_customers DROP CONSTRAINT IF EXISTS gata_customers_disabled_ck;
ALTER TABLE gata_customers ADD CONSTRAINT gata_customers_disabled_ck CHECK (
    (disabled_at IS NULL) = (disabled_by IS NULL)
    AND (disabled_note IS NULL OR disabled_at IS NOT NULL));

COMMENT ON COLUMN gata_customers.disabled_at IS
    'When the customer was disabled; NULL while enabled. Its keys and its projects'' keys are refused while it is set. The projects keep their own state.';
COMMENT ON COLUMN gata_customers.disabled_by IS
    'Key that disabled it (key id or config[n]); NULL while enabled.';
COMMENT ON COLUMN gata_customers.disabled_note IS
    'Why it was disabled, as given with the request; NULL while enabled or when no reason was given.';

ALTER TABLE gata_projects ADD COLUMN IF NOT EXISTS disabled_at TIMESTAMPTZ;
ALTER TABLE gata_projects ADD COLUMN IF NOT EXISTS disabled_by VARCHAR(100);
ALTER TABLE gata_projects ADD COLUMN IF NOT EXISTS disabled_note VARCHAR(2000);
ALTER TABLE gata_projects DROP CONSTRAINT IF EXISTS gata_projects_disabled_ck;
ALTER TABLE gata_projects ADD CONSTRAINT gata_projects_disabled_ck CHECK (
    (disabled_at IS NULL) = (disabled_by IS NULL)
    AND (disabled_note IS NULL OR disabled_at IS NOT NULL));

COMMENT ON COLUMN gata_projects.disabled_at IS
    'When the project was disabled; NULL while enabled. Its project and sync keys are refused while it is set. A project is usable when neither it nor its customer is disabled.';
COMMENT ON COLUMN gata_projects.disabled_by IS
    'Key that disabled it (key id or config[n]); NULL while enabled.';
COMMENT ON COLUMN gata_projects.disabled_note IS
    'Why it was disabled, as given with the request; NULL while enabled or when no reason was given.';

ALTER TABLE gata_api_key_events DROP CONSTRAINT IF EXISTS gata_api_key_events_event_ck;
ALTER TABLE gata_api_key_events ADD CONSTRAINT gata_api_key_events_event_ck CHECK (event IN (
    'CREATED', 'UPDATED', 'REVOKED', 'REFUSED_REVOKED', 'REFUSED_EXPIRED', 'REFUSED_ADDRESS', 'REFUSED_DISABLED',
    'PLATFORM_USED'));

COMMENT ON COLUMN gata_api_key_events.event IS
    'CREATED, UPDATED, REVOKED, REFUSED_REVOKED, REFUSED_EXPIRED, REFUSED_ADDRESS, REFUSED_DISABLED (its customer or project was disabled), or PLATFORM_USED.';
