-- GATA schema 3/10: customers, projects, and the customer and project API keys of the admin API
-- (claude/key-management-plan.md). Configured platform keys (gata.security.api-keys) are never
-- stored here.

-- ---------------------------------------------------------------------------
-- Customers and projects
-- ---------------------------------------------------------------------------

CREATE TABLE gata_customers (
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

CREATE UNIQUE INDEX gata_customers_name_uk
    ON gata_customers (lower(name))
    WHERE deleted_at IS NULL;

CREATE TRIGGER gata_customers_updated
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

CREATE TABLE gata_projects (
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

CREATE UNIQUE INDEX gata_projects_name_uk
    ON gata_projects (customer_id, lower(name))
    WHERE deleted_at IS NULL;

CREATE TRIGGER gata_projects_updated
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
-- API keys
-- ---------------------------------------------------------------------------

CREATE TABLE gata_api_keys (
    id              UUID PRIMARY KEY DEFAULT uuidv7(),
    customer_id     UUID NOT NULL
                    REFERENCES gata_customers (id) ON DELETE CASCADE,
    project_id      UUID
                    REFERENCES gata_projects (id) ON DELETE CASCADE,
    scope           VARCHAR(10) NOT NULL,
    access_level    VARCHAR(5) NOT NULL,
    title           VARCHAR(200) NOT NULL,
    description     VARCHAR(2000),
    owner_contact   VARCHAR(320) NOT NULL,
    key_sha256      CHAR(64) NOT NULL,
    key_prefix      VARCHAR(16) NOT NULL,
    allowed_cidrs   CIDR[] NOT NULL DEFAULT '{}',
    replaces_key_id UUID
                    REFERENCES gata_api_keys (id) ON DELETE SET NULL,
    created         TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_by      VARCHAR(100) NOT NULL,
    expires_at      TIMESTAMPTZ NOT NULL,
    last_used_at    TIMESTAMPTZ,
    revoked_at      TIMESTAMPTZ,
    revoked_by      VARCHAR(100),
    revoke_reason   VARCHAR(20),
    revoke_note     VARCHAR(2000),
    CONSTRAINT gata_api_keys_sha_uk UNIQUE (key_sha256),
    CONSTRAINT gata_api_keys_sha_ck CHECK (key_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT gata_api_keys_prefix_ck CHECK (key_prefix ~ '^gak_[A-Za-z0-9_-]{4,12}$'),
    CONSTRAINT gata_api_keys_scope_ck CHECK (scope IN ('CUSTOMER', 'PROJECT')),
    CONSTRAINT gata_api_keys_project_ck CHECK ((scope = 'PROJECT') = (project_id IS NOT NULL)),
    CONSTRAINT gata_api_keys_level_ck CHECK (access_level IN ('READ', 'WRITE')),
    CONSTRAINT gata_api_keys_title_ck CHECK (btrim(title) <> ''),
    CONSTRAINT gata_api_keys_contact_ck CHECK (btrim(owner_contact) <> ''),
    CONSTRAINT gata_api_keys_expiry_ck CHECK (expires_at > created),
    CONSTRAINT gata_api_keys_revoked_ck CHECK (
        (revoked_at IS NULL) = (revoked_by IS NULL)
        AND (revoked_at IS NULL) = (revoke_reason IS NULL)
        AND (revoke_note IS NULL OR revoked_at IS NOT NULL)),
    CONSTRAINT gata_api_keys_reason_ck
        CHECK (revoke_reason IS NULL OR revoke_reason IN ('COMPROMISED', 'ROTATED', 'NOT_NEEDED')),
    CONSTRAINT gata_api_keys_not_self_ck CHECK (replaces_key_id IS DISTINCT FROM id)
);

-- A title names one live key of a customer; a revoked key gives its title back.
CREATE UNIQUE INDEX gata_api_keys_title_uk
    ON gata_api_keys (customer_id, lower(title))
    WHERE revoked_at IS NULL;

CREATE INDEX gata_api_keys_customer_ix
    ON gata_api_keys (customer_id, created);

-- Keys that can still be used, by expiry: the expiringWithin filter and the expiry metric.
CREATE INDEX gata_api_keys_expiry_ix
    ON gata_api_keys (expires_at)
    WHERE revoked_at IS NULL;

-- A project key's project must belong to the key's customer. A check constraint cannot look at
-- another table, and a composite foreign key would need a unique (id, customer_id) on projects.
CREATE FUNCTION gata_api_keys_project_customer() RETURNS trigger
LANGUAGE plpgsql AS $fn$
BEGIN
    IF NEW.project_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM gata_projects p WHERE p.id = NEW.project_id AND p.customer_id = NEW.customer_id
    ) THEN
        RAISE EXCEPTION 'Project % does not belong to customer %', NEW.project_id, NEW.customer_id
            USING ERRCODE = 'foreign_key_violation';
    END IF;
    RETURN NEW;
END;
$fn$;

COMMENT ON FUNCTION gata_api_keys_project_customer() IS
    'Trigger function that refuses an API key whose project belongs to another customer.';

CREATE TRIGGER gata_api_keys_project_customer
    BEFORE INSERT OR UPDATE OF customer_id, project_id ON gata_api_keys
    FOR EACH ROW EXECUTE FUNCTION gata_api_keys_project_customer();

COMMENT ON TABLE gata_api_keys IS
    'Customer and project API keys for the admin API (X-API-Key). Only the SHA-256 of a key is stored; the key is shown once, when it is created. Configured platform keys are not stored here.';
COMMENT ON COLUMN gata_api_keys.id IS
    'Key id (UUIDv7). Named as keyRef in request logs and events.';
COMMENT ON COLUMN gata_api_keys.customer_id IS
    'Customer the key belongs to. Deleting the customer deletes its keys; soft deleting it makes them fail authentication.';
COMMENT ON COLUMN gata_api_keys.project_id IS
    'Project of a PROJECT key; NULL for a CUSTOMER key. Must belong to customer_id (checked by trigger).';
COMMENT ON COLUMN gata_api_keys.scope IS
    'CUSTOMER (every project of the customer) or PROJECT (one project).';
COMMENT ON COLUMN gata_api_keys.access_level IS
    'READ or WRITE. Each endpoint declares the level it needs.';
COMMENT ON COLUMN gata_api_keys.title IS
    'Short name of the key, unique (case-insensitive) among the customer''s keys that are not revoked.';
COMMENT ON COLUMN gata_api_keys.description IS
    'What the key is for and where it is used.';
COMMENT ON COLUMN gata_api_keys.owner_contact IS
    'Person or team to contact when the key is compromised or about to expire.';
COMMENT ON COLUMN gata_api_keys.key_sha256 IS
    'SHA-256 of the key, lowercase hex. The key has 256 random bits, so a plain hash cannot be reversed by guessing.';
COMMENT ON COLUMN gata_api_keys.key_prefix IS
    'First characters of the key (gak_ and 8 more), to recognize it in lists and logs without the secret.';
COMMENT ON COLUMN gata_api_keys.allowed_cidrs IS
    'Client address ranges the key works from. Empty: any address.';
COMMENT ON COLUMN gata_api_keys.replaces_key_id IS
    'Key this one rotates. The old key stays valid until it is revoked with reason ROTATED.';
COMMENT ON COLUMN gata_api_keys.created IS
    'When the key was created.';
COMMENT ON COLUMN gata_api_keys.created_by IS
    'Key that created it: config[n] for a configured platform key, otherwise the creating key''s id.';
COMMENT ON COLUMN gata_api_keys.expires_at IS
    'When the key stops working. Required, and never later than the creating key''s own expiry.';
COMMENT ON COLUMN gata_api_keys.last_used_at IS
    'Last successful authentication, written at most once per gata.security.keys.last-used-resolution.';
COMMENT ON COLUMN gata_api_keys.revoked_at IS
    'When the key was revoked; NULL while it can be used.';
COMMENT ON COLUMN gata_api_keys.revoked_by IS
    'Key that revoked it, as for created_by.';
COMMENT ON COLUMN gata_api_keys.revoke_reason IS
    'COMPROMISED, ROTATED, or NOT_NEEDED.';
COMMENT ON COLUMN gata_api_keys.revoke_note IS
    'Free text about the revocation, for example where the key leaked.';

CREATE TABLE gata_api_key_events (
    id          UUID PRIMARY KEY DEFAULT uuidv7(),
    key_id      UUID
                REFERENCES gata_api_keys (id) ON DELETE CASCADE,
    key_ref     VARCHAR(100) NOT NULL,
    customer_id UUID
                REFERENCES gata_customers (id) ON DELETE CASCADE,
    event       VARCHAR(20) NOT NULL,
    actor       VARCHAR(100),
    remote_addr INET,
    details     JSONB NOT NULL DEFAULT '{}'::jsonb,
    created     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_api_key_events_event_ck CHECK (event IN (
        'CREATED', 'UPDATED', 'REVOKED', 'REFUSED_REVOKED', 'REFUSED_EXPIRED', 'REFUSED_ADDRESS', 'PLATFORM_USED')),
    CONSTRAINT gata_api_key_events_stored_ck CHECK ((key_id IS NULL) = (customer_id IS NULL)),
    CONSTRAINT gata_api_key_events_details_ck CHECK (jsonb_typeof(details) = 'object')
);

CREATE INDEX gata_api_key_events_key_ix
    ON gata_api_key_events (key_id, created);

CREATE INDEX gata_api_key_events_ref_ix
    ON gata_api_key_events (key_ref, created);

COMMENT ON TABLE gata_api_key_events IS
    'What happened to API keys: administration (created, updated, revoked), refused authentications of known keys, and use of configured platform keys. Refusals and platform use are written at most once per key per gata.security.keys.event-resolution.';
COMMENT ON COLUMN gata_api_key_events.id IS
    'Event id (UUIDv7).';
COMMENT ON COLUMN gata_api_key_events.key_id IS
    'Stored key the event is about; NULL for a configured platform key.';
COMMENT ON COLUMN gata_api_key_events.key_ref IS
    'Key id as text, or config[n] for a configured platform key.';
COMMENT ON COLUMN gata_api_key_events.customer_id IS
    'Customer of the stored key; NULL for a configured platform key.';
COMMENT ON COLUMN gata_api_key_events.event IS
    'CREATED, UPDATED, REVOKED, REFUSED_REVOKED, REFUSED_EXPIRED, REFUSED_ADDRESS, or PLATFORM_USED.';
COMMENT ON COLUMN gata_api_key_events.actor IS
    'Key that made an administrative change (key id or config[n]); NULL for authentication events.';
COMMENT ON COLUMN gata_api_key_events.remote_addr IS
    'Client address of the request, after forwarded headers.';
COMMENT ON COLUMN gata_api_key_events.details IS
    'Event data, for example the fields an update changed, or the method and path of a refused request.';
COMMENT ON COLUMN gata_api_key_events.created IS
    'When the event happened.';
