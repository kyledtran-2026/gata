-- History of what was done to customers and projects as a whole: disabled, enabled, deleted. The
-- columns on gata_customers and gata_projects hold only the current state; enabling clears them.
-- Idempotent.

CREATE TABLE IF NOT EXISTS gata_tenant_events (
    id          UUID PRIMARY KEY DEFAULT uuidv7(),
    customer_id UUID NOT NULL
                REFERENCES gata_customers (id) ON DELETE CASCADE,
    project_id  UUID
                REFERENCES gata_projects (id) ON DELETE CASCADE,
    event       VARCHAR(20) NOT NULL,
    actor       VARCHAR(100),
    remote_addr INET,
    note        VARCHAR(2000),
    created     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_tenant_events_event_ck CHECK (event IN ('DISABLED', 'ENABLED', 'DELETED'))
);

CREATE INDEX IF NOT EXISTS gata_tenant_events_customer_ix
    ON gata_tenant_events (customer_id, created);

-- Serves the history of every customer, and the foreign key when a project is purged.
CREATE INDEX IF NOT EXISTS gata_tenant_events_created_ix
    ON gata_tenant_events (created);
CREATE INDEX IF NOT EXISTS gata_tenant_events_project_ix
    ON gata_tenant_events (project_id)
    WHERE project_id IS NOT NULL;

DROP TRIGGER IF EXISTS gata_tenant_events_fixed ON gata_tenant_events;
CREATE TRIGGER gata_tenant_events_fixed
    BEFORE UPDATE ON gata_tenant_events
    FOR EACH ROW EXECUTE FUNCTION gata_reject_update();

COMMENT ON TABLE gata_tenant_events IS
    'History of customers and projects being disabled, enabled, and deleted: one row per change, written in the transaction that makes it and never updated. Kept after a soft delete; removed only when the customer or project is purged.';
COMMENT ON COLUMN gata_tenant_events.id IS
    'Event id (UUIDv7).';
COMMENT ON COLUMN gata_tenant_events.customer_id IS
    'Customer the event is about, or the customer of its project.';
COMMENT ON COLUMN gata_tenant_events.project_id IS
    'Project the event is about; NULL when it is about the customer. Projects deleted together with their customer have no event of their own.';
COMMENT ON COLUMN gata_tenant_events.event IS
    'DISABLED, ENABLED, or DELETED.';
COMMENT ON COLUMN gata_tenant_events.actor IS
    'Key that made the change (key id or config[n]); NULL for a deletion made before this table existed.';
COMMENT ON COLUMN gata_tenant_events.remote_addr IS
    'Client address of the request, after forwarded headers; NULL for a change made before this table existed.';
COMMENT ON COLUMN gata_tenant_events.note IS
    'Why it was disabled, as given with the request; NULL when no reason was given and for other events.';
COMMENT ON COLUMN gata_tenant_events.created IS
    'When the change was made.';

-- What the rows still tell about changes made before this table existed.
INSERT INTO gata_tenant_events (customer_id, event, actor, note, created)
SELECT c.id, 'DISABLED', c.disabled_by, c.disabled_note, c.disabled_at
FROM gata_customers c
WHERE c.disabled_at IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM gata_tenant_events e
                  WHERE e.customer_id = c.id AND e.project_id IS NULL AND e.event = 'DISABLED');

INSERT INTO gata_tenant_events (customer_id, project_id, event, actor, note, created)
SELECT p.customer_id, p.id, 'DISABLED', p.disabled_by, p.disabled_note, p.disabled_at
FROM gata_projects p
WHERE p.disabled_at IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM gata_tenant_events e WHERE e.project_id = p.id AND e.event = 'DISABLED');

INSERT INTO gata_tenant_events (customer_id, event, created)
SELECT c.id, 'DELETED', c.deleted_at
FROM gata_customers c
WHERE c.deleted_at IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM gata_tenant_events e
                  WHERE e.customer_id = c.id AND e.project_id IS NULL AND e.event = 'DELETED');

-- Deleting a customer gives its projects the same deleted_at; those have no event of their own.
INSERT INTO gata_tenant_events (customer_id, project_id, event, created)
SELECT p.customer_id, p.id, 'DELETED', p.deleted_at
FROM gata_projects p
JOIN gata_customers c ON c.id = p.customer_id
WHERE p.deleted_at IS NOT NULL
  AND p.deleted_at IS DISTINCT FROM c.deleted_at
  AND NOT EXISTS (SELECT 1 FROM gata_tenant_events e WHERE e.project_id = p.id AND e.event = 'DELETED');
