# API key management and tenant access

Customer and project API keys, and the checks that limit every admin endpoint to what the calling key may reach. Together with `claude/tenancy-readiness.md` this is GATA-IN's access model. Sync keys (`release-format.md`, section 9, and `claude/release-operations.md`) are a separate credential with their own filter chain.

## Decisions

| # | Decision | Why |
|---|---|---|
| D1 | Three key scopes: `PLATFORM` (configured), `CUSTOMER` and `PROJECT` (stored) | A customer key reaches all of its customer's projects. A project key reaches only its project. |
| D2 | Two access levels: `READ` and `WRITE` | Each endpoint declares the level it needs. The HTTP method doesn't decide it: search and evaluate are `POST` and only read. |
| D3 | Platform keys exist only in `gata.security.api-keys`, never in the database | Bootstrap and break-glass. No API call can create the highest privilege, and a leaked database dump grants nothing beyond one customer. |
| D4 | Operations that create credentials (API keys, sync keys), create or delete projects, or change customer-owned profiles need a `CUSTOMER` key or a platform key | A per-project tool never mints credentials or changes what its sibling projects share. |
| D5 | A key never creates a key stronger than itself: not a wider scope, not a higher level, not a later expiry | Prevents escalation. A chain of keys can never outlive the key at its root, so platform operators renew customer keys at the end of their lifetime. |
| D6 | Expiry is required, with a configured default and maximum lifetime | Keys that never expire are the ones still working years later. |
| D7 | A resource of another tenant is 404. A resource the key knows of but can't act on (wrong level, project key on a customer operation, tenant key on a platform endpoint) is 403. Both are ProblemDetail documents | Same rule as the sync API: a key does not learn what exists outside its scope. |
| D8 | Deny by default. A handler without an access annotation is refused to every stored key, and `AccessRegistryTest` fails the build | A forgotten check breaks the build, not a customer's data. |

## Access rules

`AccessPolicy.decide` is a pure function of the caller, the owner of the resource, the level needed, and whether the operation needs a customer key. It is unit-tested on its own and called by both the interceptor and `AccessGuard`.

| Caller | Shared resource (built-in profile) | Its own customer's resource | Another customer's resource | Its own project | A sibling project |
|---|---|---|---|---|---|
| `Platform` | allow | allow | allow | allow | allow |
| `Customer` `READ` | `READ` only, else 403 | `READ` only, else 403 | 404 | `READ` only, else 403 | (same as own project) |
| `Customer` `WRITE` | `READ` only, else 403 | allow | 404 | allow | (same as own project) |
| `Project` `READ` | `READ` only, else 403 | `READ` only, else 403 | 404 | `READ` only; customer operations 403 | 404 |
| `Project` `WRITE` | `READ` only, else 403 | `READ` only, else 403 | 404 | allow; customer operations 403 | 404 |

## Schema: `V1_03__tenants_and_keys.sql`

With a COMMENT on every table and column, as every migration.

### `gata_api_keys`

| Column | Type | Notes |
|---|---|---|
| `id` | `UUID` PK `DEFAULT uuidv7()` | |
| `customer_id` | `UUID NOT NULL` → `gata_customers ON DELETE CASCADE` | Every stored key belongs to a customer |
| `project_id` | `UUID` → `gata_projects ON DELETE CASCADE` | Set exactly for `PROJECT` keys |
| `scope` | `VARCHAR(10)` | `CUSTOMER` or `PROJECT` |
| `access_level` | `VARCHAR(5)` | `READ` or `WRITE` |
| `title` | `VARCHAR(200) NOT NULL` | Unique per customer among keys that are not revoked |
| `description` | `VARCHAR(2000)` | |
| `owner_contact` | `VARCHAR(320) NOT NULL` | Person or team to call when the key is compromised or about to expire |
| `key_sha256` | `CHAR(64) NOT NULL UNIQUE` | Hash of the key; the key itself is never stored |
| `key_prefix` | `VARCHAR(16) NOT NULL` | `gak_` plus 8 characters, to recognize a key in lists and logs |
| `allowed_cidrs` | `CIDR[] NOT NULL DEFAULT '{}'` | Empty: any address |
| `replaces_key_id` | `UUID` → `gata_api_keys ON DELETE SET NULL` | The key this one rotates |
| `created` | `TIMESTAMPTZ NOT NULL DEFAULT now()` | |
| `created_by` | `VARCHAR(100) NOT NULL` | `config[n]` for a platform key, or the creating key's id |
| `expires_at` | `TIMESTAMPTZ NOT NULL` | |
| `last_used_at` | `TIMESTAMPTZ` | Written at most once per `last-used-resolution` per key |
| `revoked_at`, `revoked_by` | `TIMESTAMPTZ`, `VARCHAR(100)` | |
| `revoke_reason` | `VARCHAR(20)` | `COMPROMISED`, `ROTATED`, `NOT_NEEDED`, `OWNER_DELETED` (only set by deleting the customer or project) |
| `revoke_note` | `VARCHAR(2000)` | |

Constraints and indexes:

- `CHECK ((scope = 'PROJECT') = (project_id IS NOT NULL))`.
- `CHECK (expires_at > created)`.
- `CHECK ((revoked_at IS NULL) = (revoked_by IS NULL) AND (revoked_at IS NULL) = (revoke_reason IS NULL))`.
- Trigger `gata_api_keys_project_customer` refuses a `project_id` whose project belongs to another customer.
- Unique `(customer_id, lower(title)) WHERE revoked_at IS NULL`.
- `(customer_id, created)` for the list. Partial `(expires_at) WHERE revoked_at IS NULL` for expiry warnings.

### `gata_api_key_events`

| Column | Type | Notes |
|---|---|---|
| `id` | `UUID` PK | |
| `key_id` | `UUID` → `gata_api_keys ON DELETE CASCADE` | NULL for platform keys |
| `key_ref` | `VARCHAR(100) NOT NULL` | Key id, or `config[n]` |
| `customer_id` | `UUID` → `gata_customers ON DELETE CASCADE` | NULL for platform keys |
| `event` | `VARCHAR(20)` | `CREATED`, `UPDATED`, `REVOKED`, `REFUSED_REVOKED`, `REFUSED_EXPIRED`, `REFUSED_ADDRESS`, `REFUSED_DISABLED`, `PLATFORM_USED` |
| `actor` | `VARCHAR(100)` | The key that made the change, for `CREATED`, `UPDATED` and `REVOKED` |
| `remote_addr` | `INET` | |
| `details` | `JSONB NOT NULL DEFAULT '{}'` | For example the fields an update changed, or the method and path of a refused request |
| `created` | `TIMESTAMPTZ NOT NULL DEFAULT now()` | |

`REFUSED_*` and `PLATFORM_USED` are written at most once per key per `event-resolution`, so a client retrying with a revoked key, or a script using the platform key in a loop, does not flood the table. Request logs carry every call (see *Authentication*).

*Why a table and not only logs:* after a compromise, the first questions are when the key was created, by whom, when it was revoked and whether it was tried afterwards. Those answers should survive log retention and be queryable by `key_id`.

## Keys, principals and the policy

Package `net.peaxy.gata.intake.security`.

- **`ApiKeys`** (pure, unit-tested): `generate()` returns `gak_` plus 32 random bytes from `SecureRandom`, base64url without padding. Also `sha256(String)` and `prefix(String)`. Same shape as `SyncKeys` with a different prefix, so a leaked key says which kind it is.
  *Why SHA-256 and not bcrypt:* the key has 256 bits of entropy, so it can't be guessed from its hash. A slow hash only protects low-entropy passwords, and it would add tens of milliseconds to every request.
- **`Level`**: `READ`, `WRITE`, with `boolean covers(Level needed)`.
- **`ApiPrincipal`**, sealed:

```java
public sealed interface ApiPrincipal {

    Level level();

    /** A key from gata.security.api-keys, named by its position so logs never contain it. */
    record Platform(String keyRef) implements ApiPrincipal {
        @Override
        public Level level() {
            return Level.WRITE;
        }
    }

    record Customer(UUID keyId, UUID customerId, Level level, Instant expiresAt) implements ApiPrincipal {
    }

    record Project(UUID keyId, UUID customerId, UUID projectId, Level level, Instant expiresAt)
            implements ApiPrincipal {
    }
}
```

- **`Owner`**, sealed: `Shared()`, `OfCustomer(UUID customerId)`, `OfProject(UUID customerId, UUID projectId)`. This is what `TenantResolver` returns for a resource.
- **`AccessPolicy`**, the table under [Access rules](#access-rules) as code:

```java
public final class AccessPolicy {

    public enum Decision { ALLOW, NOT_FOUND, FORBIDDEN }

    /** Whether the operation is open to project keys, or needs a customer key (D4). */
    public enum Holder { ANY_KEY, CUSTOMER_KEY }

    private AccessPolicy() {
    }

    public static Decision decide(ApiPrincipal caller, Owner owner, Level needed, Holder holder) {
        return switch (caller) {
            case ApiPrincipal.Platform p -> Decision.ALLOW;
            case ApiPrincipal.Customer c -> switch (owner) {
                case Owner.Shared s -> readOnly(needed);
                case Owner.OfCustomer o -> sameCustomer(o.customerId(), c.customerId(), c.level(), needed);
                case Owner.OfProject o -> sameCustomer(o.customerId(), c.customerId(), c.level(), needed);
            };
            case ApiPrincipal.Project p -> switch (owner) {
                case Owner.Shared s -> readOnly(needed);
                case Owner.OfCustomer o -> !o.customerId().equals(p.customerId()) ? Decision.NOT_FOUND
                        : holder == Holder.CUSTOMER_KEY ? Decision.FORBIDDEN
                        : readOnly(needed);
                case Owner.OfProject o -> !o.projectId().equals(p.projectId()) ? Decision.NOT_FOUND
                        : holder == Holder.CUSTOMER_KEY ? Decision.FORBIDDEN
                        : level(p.level(), needed);
            };
        };
    }

    private static Decision sameCustomer(UUID owner, UUID caller, Level have, Level needed) {
        return owner.equals(caller) ? level(have, needed) : Decision.NOT_FOUND;
    }

    private static Decision readOnly(Level needed) {
        return needed == Level.READ ? Decision.ALLOW : Decision.FORBIDDEN;
    }

    private static Decision level(Level have, Level needed) {
        return have.covers(needed) ? Decision.ALLOW : Decision.FORBIDDEN;
    }
}
```

*Why nested exhaustive switches:* a new scope or owner kind fails to compile here until every combination has a decision.

## Authentication

### Configured platform keys

`ApiKeyProperties` accepts plain keys and `sha256:<hex>` entries in `gata.security.api-keys`. At startup every entry is reduced to a `ConfiguredKey(String ref, byte[] sha256)`, with `ref` = `config[0]`, `config[1]`, and so on. A plain entry logs a warning recommending its hash, without printing the key. `gata-in keys new-api-key` prints a new key and the `sha256:` line to put in `deploy/.env`. The keys it creates start with `gpk_`, so the three kinds of key (`gpk_` platform, `gak_` stored, `gsk_` sync) are told apart at a glance and by secret scanners.

*Why compare hashes for configured keys too:* one comparison path for both formats, and production configuration never has to contain a usable key.

### `ApiKeyAuthenticator` and `ApiKeyAuthenticationFilter`

`ApiKeyAuthenticator` holds the rules and depends only on the `ApiKeyStore` interface (implemented by `ApiKeyRepository`), so it is unit-tested with an in-memory store. The filter only moves its result into the security context. For each request with an `X-API-Key` header:

1. Hash the presented value once.
2. Compare it in constant time with every configured hash, without stopping at the first match. A match sets `Platform(ref)` and records `PLATFORM_USED` (throttled).
3. Otherwise, if the value starts with `gak_`, look the hash up in one query:

   ```sql
   SELECT k.id, k.customer_id, k.project_id, k.scope, k.access_level, k.expires_at,
          k.revoked_at, k.allowed_cidrs,
          (c.deleted_at IS NOT NULL OR p.deleted_at IS NOT NULL) AS owner_deleted,
          (c.disabled_at IS NOT NULL OR p.disabled_at IS NOT NULL) AS owner_disabled
   FROM gata_api_keys k
   JOIN gata_customers c ON c.id = k.customer_id
   LEFT JOIN gata_projects p ON p.id = k.project_id
   WHERE k.key_sha256 = :sha256
   ```

   - No row: unauthenticated.
   - `revoked_at` set, or the customer or project soft deleted (`OwnerState.DELETED`): unauthenticated, event `REFUSED_REVOKED`.
   - `expires_at` passed: unauthenticated, event `REFUSED_EXPIRED`.
   - The customer or project disabled (`OwnerState.DISABLED`): unauthenticated, event `REFUSED_DISABLED`.
   - `allowed_cidrs` not empty and the client address in none of them: unauthenticated, event `REFUSED_ADDRESS`. The client address comes from Spring's forwarded-header support, as for the sync API.
   - Otherwise set `Customer` or `Project` and update `last_used_at` if the last write is older than `last-used-resolution`.
4. Put `keyRef` in the MDC for the request and remove it in `finally`, so every log line of the request names the key.

Every refusal gets the same 401 problem document. The response doesn't say whether the key was unknown, revoked or expired. The event table says it for operators.

When the caller's key expires within `expiry-warning`, the response carries `Gata-Key-Expires: <ISO instant>`, so tools can warn before they break.

No cache: one indexed query per request, so a revocation takes effect on the next request.

### `CurrentCaller`

The only reader of the principal (tenancy readiness, R5):

```java
@Component
public class CurrentCaller {

    public ApiPrincipal get() {
        Authentication auth = SecurityContextHolder.getContextHolderStrategy().getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof ApiPrincipal principal) {
            return principal;
        }
        throw new IllegalStateException("No API principal: called outside an authenticated admin request");
    }
}
```

### Settings `gata.security.keys.*`

| Setting | Default | Meaning |
|---|---|---|
| `default-lifetime` | `P90D` | Expiry when a create request gives none |
| `max-lifetime` | `P365D` | Latest expiry a create request may ask for |
| `expiry-warning` | `P14D` | When `Gata-Key-Expires` is sent and `expiringWithin` lists a key |
| `last-used-resolution` | `PT1M` | Smallest interval between `last_used_at` writes for one key |
| `event-resolution` | `PT1M` | Smallest interval between throttled events for one key |

## Authorization framework

### Annotations

Every handler method in the admin API carries exactly one of these:

```java
/** The operation acts on one resource named by a path variable. */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Access {
    ResourceType type();
    String param();
    Level level();
    AccessPolicy.Holder holder() default AccessPolicy.Holder.ANY_KEY;
    boolean whileDisabled() default false;   // open to WRITE while the owner is disabled
}

/** Only configured platform keys. */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface PlatformOnly {
}

/**
 * Open to every key at this level; the handler scopes the work with AccessGuard (lists, bodies
 * naming projects, uploads whose project is inside the file). The reason is required, so each one
 * is a decision a reviewer can read.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Unscoped {
    Level level();
    String reason();
}
```

`ResourceType`: `CUSTOMER`, `PROJECT`, `DOCUMENT`, `RUN`, `CHUNK`, `IMAGE`, `SOURCE`, `SYNC`, `RELEASE`, `EXTRACTION_PROFILE`, `QUESTION_PROFILE`, `API_KEY`, `LEARNING_SESSION`. Each type declares its label and its API collection (`learning-sessions`) together; `AccessRegistryTest` checks that an `@Access` handler's path starts with its type's collection and that no two types share one.

### `TenantResolver`

An interface with one method, `Optional<Owner> owner(ResourceType type, UUID id)`, so `AccessGuard` and `AccessRules` are tested without a database. `JdbcTenantResolver` implements it with one indexed query per type chosen by an exhaustive switch, so a new `ResourceType` doesn't compile without its query. Soft-deleted customers and projects resolve to empty, the same as a missing row.

| Type | Query |
|---|---|
| `CUSTOMER` | `gata_customers` by id |
| `PROJECT` | `gata_projects` by id |
| `DOCUMENT` | `gata_documents` → `gata_projects` |
| `RUN` | `gata_ingestion_runs` → `gata_document_versions` → `gata_documents` → `gata_projects` |
| `CHUNK` | `gata_chunks.project_id` → `gata_projects` |
| `IMAGE` | `gata_images.ingestion_run_id`, then as `RUN` |
| `SOURCE` | `gata_sources.project_id` → `gata_projects` |
| `SYNC` | `gata_source_syncs` → `gata_sources` → `gata_projects` |
| `RELEASE` | `gata_releases.project_id` → `gata_projects` |
| `EXTRACTION_PROFILE`, `QUESTION_PROFILE` | `customer_id`: NULL is `Shared`, otherwise `OfCustomer` |
| `API_KEY` | `gata_api_keys`: `OfCustomer` |
| `LEARNING_SESSION` | `gata_learning_sessions.project_id` → `gata_projects` |

For example, a run:

```sql
SELECT p.customer_id, p.id AS project_id
FROM gata_ingestion_runs r
JOIN gata_document_versions v ON v.id = r.version_id
JOIN gata_documents d ON d.id = v.document_id
JOIN gata_projects p ON p.id = d.project_id
JOIN gata_customers c ON c.id = p.customer_id
WHERE r.id = :id AND p.deleted_at IS NULL AND c.deleted_at IS NULL
```

Each join is a primary-key lookup, which is what tenancy readiness R1 requires of child tables.

### `AccessRules` and `AccessInterceptor`

`AccessRules.check` makes the decision from a handler's annotations and path variables, and is unit-tested directly. `AccessInterceptor`, a `HandlerInterceptor` registered by `AccessWebConfig` for `/api/**` except `/api/v1/sync/**`, only extracts them. The check:

- `@PlatformOnly`: allow `Platform`, otherwise 403.
- `@Access`: read the path variable named by `param` from `HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE`. An id that isn't a UUID is 400, decided here rather than left to argument binding, so the check never depends on the handler failing later. Resolve the owner, where an empty result is 404, then apply `AccessPolicy.decide`.
- `@Unscoped`: check only the level. The handler applies `AccessGuard`.
- No annotation: allow `Platform`, 403 for any stored key (D8).

### Disabled customers and projects

While a customer or project is disabled, `READ` operations on its resources work and `WRITE` operations are refused with 409 for every key, platform keys included. `AccessGuard.require` checks it last, after `AccessPolicy.decide`, with `TenantResolver.disabledBy(owner)`; reads make no second query. Operations that enable, stop or withdraw something set `whileDisabled = true`: enabling, disabling and deleting a project, revoking an API key or a sync key, and retiring a release. `@PlatformOnly` operations on the customer itself are not checked.

### Exceptions

Sealed `AccessException` with `NotFound(ResourceType, UUID)`, `Forbidden(String reason)`, `Disabled(ResourceType, UUID)` (409) and `InvalidId` (400). Handled by `AccessExceptionHandler` (`@RestControllerAdvice`) as ProblemDetail. Exceptions from `preHandle` go through the same resolvers as handler exceptions. `NotFound` uses the wording the resource's own 404 uses (for example "Run … not found"), so a foreign id and a missing id read the same.

### `AccessGuard`

For services and `@Unscoped` handlers:

- `requireProjects(Collection<UUID> projectIds, Level level)`: every id must resolve and pass, or the first that fails ends the request with 404 or 403.
- `requireProject(UUID projectId, Level level)` and `requireCustomer(UUID customerId, Level level)`.
- `scope(@Nullable UUID customerId, @Nullable UUID projectId)` returns a `Scope(@Nullable UUID customerId, @Nullable UUID projectId)` for list queries, where a null field does not restrict. Requested ids are checked first. For a `Customer` key the customer is fixed to its own; for a `Project` key the project is fixed to its own. A platform key gets what it asked for, or no restriction.
- `reach()` returns the caller's own `Scope` without a database call, for lists that take no filters.

## Endpoint annotations

`AccessRegistryTest` walks `RequestMappingHandlerMapping`. It fails when a handler under `/api/` has no access annotation or more than one, and when an `@Access.param` names a path variable the mapping doesn't have. `/api/v1/sync/**` is excluded, because its own filter chain decides it.

| Controller | Endpoint | Annotation |
|---|---|---|
| `CustomerController` | `POST /customers` | `@PlatformOnly` |
| | `GET /customers` | `@Unscoped(READ)`: a tenant key sees its own customer |
| | `GET /customers/{customerId}` | `@Access(CUSTOMER, customerId, READ)` |
| | `PUT`, `DELETE /customers/{customerId}`, `POST …/disable`, `…/enable`, `GET /customers/events` | `@PlatformOnly` |
| | `GET /customers/{customerId}/events` | `@Access(CUSTOMER, customerId, READ, CUSTOMER_KEY)` |
| | `POST /customers/{customerId}/projects` | `@Access(CUSTOMER, customerId, WRITE, CUSTOMER_KEY)` |
| | `GET /customers/{customerId}/projects` | `@Access(CUSTOMER, customerId, READ)`: a project key sees its project only |
| `ProjectController` | `GET /projects/{projectId}` | `@Access(PROJECT, projectId, READ)` |
| | `PUT /projects/{projectId}` | `@Access(PROJECT, projectId, WRITE)` |
| | `DELETE /projects/{projectId}`, `POST …/disable`, `…/enable` | `@Access(PROJECT, projectId, WRITE, CUSTOMER_KEY, whileDisabled)` |
| `IngestionController` | `POST /projects/{projectId}/documents` | `@Access(PROJECT, projectId, WRITE)` |
| | `GET /runs/{runId}` | `@Access(RUN, runId, READ)` |
| | `POST /runs/{runId}/retrigger` | `@Access(RUN, runId, WRITE)` |
| `IngestionSettingsController` | `GET /projects/{projectId}/ingestion-settings`, `GET …/ingestion` | `@Access(PROJECT, projectId, READ)` |
| | `PUT …/ingestion-settings`, `POST …/ingestion/release` | `@Access(PROJECT, projectId, WRITE)` |
| | `POST /runs/{runId}/release` | `@Access(RUN, runId, WRITE)` |
| | `GET /documents/{documentId}/extraction-profile` | `@Access(DOCUMENT, documentId, READ)` |
| | `PUT`, `DELETE /documents/{documentId}/extraction-profile` | `@Access(DOCUMENT, documentId, WRITE)` |
| `DocumentParseOptionsController` | `GET /documents/{documentId}/parse-options` | `@Access(DOCUMENT, documentId, READ)` |
| | `PUT`, `DELETE /documents/{documentId}/parse-options` | `@Access(DOCUMENT, documentId, WRITE)` |
| `DocumentSubjectController` | `GET /documents/{documentId}/subject` | `@Access(DOCUMENT, documentId, READ)` |
| | `PUT`, `DELETE /documents/{documentId}/subject` | `@Access(DOCUMENT, documentId, WRITE)` |
| `DocumentFacetController` | `GET /projects/{projectId}/facets` | `@Access(PROJECT, projectId, READ)` |
| | `GET /documents/{documentId}/facets` | `@Access(DOCUMENT, documentId, READ)` |
| | `POST /documents/{documentId}/facets`, `PUT …/facets/{facetId}` | `@Access(DOCUMENT, documentId, WRITE)`: the facet must be the document's |
| `TextLayerCheckController` | `GET /documents/{documentId}/text-layer-check` | `@Access(DOCUMENT, documentId, READ)`: read-only; stores nothing |
| `RunRefreshController` | `POST /runs/{runId}/refresh` | `@Access(RUN, runId, WRITE)` |
| | `POST /projects/{projectId}/refresh` | `@Access(PROJECT, projectId, WRITE)` |
| `PipelineStatusController` | `GET /pipeline/summary`, `/active`, `/runs` | `@Unscoped(READ)`: `AccessGuard.scope` |
| | `GET /pipeline/runs/{runId}`, `…/attempts` | `@Access(RUN, runId, READ)` |
| `SourceController` | `GET /projects/{projectId}/sources` | `@Access(PROJECT, projectId, READ)` |
| | `POST /projects/{projectId}/sources` | `@Access(PROJECT, projectId, WRITE)` |
| | `GET /sources/{sourceId}`, `GET …/syncs` | `@Access(SOURCE, sourceId, READ)` |
| | `PUT`, `DELETE /sources/{sourceId}`, `POST …/sync` | `@Access(SOURCE, sourceId, WRITE)` |
| | `GET /syncs/{syncId}` | `@Access(SYNC, syncId, READ)` |
| | `POST /documents/{documentId}/retire`, `/restore`, `DELETE /documents/{documentId}` | `@Access(DOCUMENT, documentId, WRITE)` |
| `SearchController` | `POST /search`, `POST /search/evaluate` | `@Unscoped(READ)`: `requireProjects` on the project ids in the body |
| `ImageController` | `GET /images/{id}` | `@Access(IMAGE, id, READ)` |
| `SectionController` | `GET /runs/{runId}/sections` | `@Access(RUN, runId, READ)` |
| | `GET /chunks/{chunkId}/section` | `@Access(CHUNK, chunkId, READ)` |
| `ChunkReferenceController` | `GET /chunks/{chunkId}/references` | `@Access(CHUNK, chunkId, READ)` |
| | `GET /runs/{runId}/references` | `@Access(RUN, runId, READ)` |
| `SplitWordController` | `GET /runs/{runId}/split-words` | `@Access(RUN, runId, READ)` |
| | `GET /projects/{projectId}/split-words`, `GET …/split-word-decisions` | `@Access(PROJECT, projectId, READ)` |
| | `POST …/split-words/decide`, `PUT`, `DELETE …/split-word-decisions/{formKey}` | `@Access(PROJECT, projectId, WRITE)` |
| `SpacedClauseController` | `GET /runs/{runId}/spaced-clauses` | `@Access(RUN, runId, READ)` |
| | `GET /projects/{projectId}/spaced-clauses`, `GET …/spaced-fragments` | `@Access(PROJECT, projectId, READ)` |
| `SpacingDecisionController` | `GET /projects/{projectId}/spacing-decisions`, `GET …/spacing-decisions/word-candidates` | `@Access(PROJECT, projectId, READ)` |
| | `POST /projects/{projectId}/spaced-clauses/decide`, `PUT …/spacing-decisions`, `DELETE …/spacing-decisions/{decisionId}` | `@Access(PROJECT, projectId, WRITE)` |
| `GarbledWordController` | `GET /runs/{runId}/garbled` | `@Access(RUN, runId, READ)` |
| | `GET /projects/{projectId}/garbled-documents` | `@Access(PROJECT, projectId, READ)` |
| `TermController` | `GET /runs/{runId}/terms` | `@Access(RUN, runId, READ)` |
| | `GET /projects/{projectId}/terms` | `@Access(PROJECT, projectId, READ)` |
| `ProjectWordController` | `GET /projects/{projectId}/words` | `@Access(PROJECT, projectId, READ)` |
| | `PUT`, `DELETE /projects/{projectId}/words/{word}` | `@Access(PROJECT, projectId, WRITE)` |
| `BaselineController` | `GET /projects/{projectId}/baseline` | `@Access(PROJECT, projectId, READ)` |
| | `POST`, `DELETE /projects/{projectId}/baseline` | `@Access(PROJECT, projectId, WRITE)` |
| `TableClassificationController` | `GET /documents/{documentId}/table-classification` | `@Access(DOCUMENT, documentId, READ)` |
| | `GET /projects/{projectId}/table-classification` | `@Access(PROJECT, projectId, READ)` |
| `QuestionPreviewController` | `GET`, `POST /chunks/{chunkId}/question-preview` | `@Access(CHUNK, chunkId, READ)`: a `profileId` goes through `requireVisible` |
| | `GET /projects/{projectId}/question-preview/sample` | `@Access(PROJECT, projectId, READ)` |
| `StoredQuestionController` | `GET /projects/{projectId}/questions/sample` | `@Access(PROJECT, projectId, READ)`: `documentIds` must be documents of the project |
| | `GET /documents/{documentId}/questions`, `…/questions/summary` | `@Access(DOCUMENT, documentId, READ)`: `runId` and the cursor's run must be runs of the document |
| `QuestionProfileController`, `ExtractionProfileController` | `POST /customers/{customerId}/…-profiles` | `@Access(CUSTOMER, customerId, WRITE, CUSTOMER_KEY)` |
| | `GET /customers/{customerId}/…-profiles` | `@Access(CUSTOMER, customerId, READ)` |
| | `GET /…-profiles` (built-ins), `POST /…-profiles/validate` | `@Unscoped(READ)`: no tenant data |
| | `GET /…-profiles/{profileId}`, `…/source` | `@Access(…_PROFILE, profileId, READ)` |
| | `GET /projects/{projectId}/question-profile` | `@Access(PROJECT, projectId, READ)` |
| | `PUT`, `DELETE /projects/{projectId}/question-profile` | `@Access(PROJECT, projectId, WRITE)`: the profile goes through `requireVisible` |
| | `GET /projects/{projectId}/extraction-profiles/recommendations` | `@Access(PROJECT, projectId, READ)` |
| | `GET /documents/{documentId}/extraction-preview` | `@Access(DOCUMENT, documentId, READ)`: a `profileId` goes through `requireVisible` |
| | `POST /documents/{documentId}/extraction-preview` (YAML body) | `@Access(DOCUMENT, documentId, READ)`: previews an unsaved profile; stores nothing |
| `RerunSuggestionController` | `GET /projects/{projectId}/extraction-profiles/rerun-suggestions` | `@Access(PROJECT, projectId, READ)` |
| `LearningSessionController` | `POST /projects/{projectId}/learning-sessions` | `@Access(PROJECT, projectId, WRITE)` |
| | `GET /projects/{projectId}/learning-sessions` | `@Access(PROJECT, projectId, READ)` |
| | `GET /learning-sessions/{sessionId}`, `…/report`, `…/proposals/{proposalId}`, `…/proposals/{proposalId}/preview` | `@Access(LEARNING_SESSION, sessionId, READ)`: the service checks that the proposal and the previewed document belong to the session |
| | `POST …/samples`, `PUT`, `DELETE …/samples/{documentId}`, `POST …/analyze`, `…/apply`, `…/cancel`, `…/proposals/{proposalId}/reject` | `@Access(LEARNING_SESSION, sessionId, WRITE)`: added documents and apply's profile ids are checked against the session's project and customer |
| | `POST …/proposals/{proposalId}/accept` | `@Access(LEARNING_SESSION, sessionId, WRITE, CUSTOMER_KEY)`: saves a profile of the customer, as `POST /customers/{customerId}/extraction-profiles` does |
| `ExtractionFitController` | `GET /projects/{projectId}/extraction-fit` | `@Access(PROJECT, projectId, READ)` |
| `ProjectQueryInstructionController` | `GET` the instruction and its history | `@Access(PROJECT, projectId, READ)` |
| | `PUT`, `DELETE` the instruction | `@Access(PROJECT, projectId, WRITE)` |
| `ReleaseController` | `GET /projects/{projectId}/releases` | `@Access(PROJECT, projectId, READ)` |
| | `POST /projects/{projectId}/releases`, `PUT …/evaluation-set` | `@Access(PROJECT, projectId, WRITE)` |
| | `GET /releases/{id}`, `…/manifest`, `…/package` | `@Access(RELEASE, id, READ)` |
| | `POST /releases/{id}/publish`, `/retire`, `DELETE /releases/{id}` | `@Access(RELEASE, id, WRITE)` |
| | `PUT /documents/{documentId}/release-required` | `@Access(DOCUMENT, documentId, WRITE)` |
| `FeedbackController` | `POST /feedback` | `@Unscoped(WRITE)`: the bundle's release decides the project; checked before anything is stored |
| | `GET /releases/{id}/feedback/summary` | `@Access(RELEASE, id, READ)` |
| `SyncKeyController` | `GET /projects/{projectId}/sync-keys` | `@Access(PROJECT, projectId, READ)` |
| | `POST`, `DELETE /projects/{projectId}/sync-keys…` | `@Access(PROJECT, projectId, WRITE, CUSTOMER_KEY)` |
| `MetricsController` | `GET /metrics/**` | `@Unscoped(READ)`: `AccessGuard.scope` on `customerId` and `projectId` |
| `VersionController` | version | `@Unscoped(READ)`: no tenant data |
| `EnumCatalogController` | `GET /enums`, `GET /enums/{name}` | `@Unscoped(READ)`: the values describe the API, not a tenant's data (`claude/enums.md`) |
| `AppConfigController`, `EmbeddingSpaceController`, `EmbeddingBackfillController`, `DevEnvController`, `LlmTestController`, `RerankTestController`, `ImageDescriptionTestController` | all | `@PlatformOnly` |
| `ServiceController` | `GET /services`, `POST /services/{service}/resume`, `GET /services/outages`, `GET /lanes` | `@PlatformOnly`: server URLs and errors, and every tenant's runs. A project sees its own share in `GET /projects/{projectId}/ingestion` and `GET /runs/{runId}` |
| `ApiKeyController` | `POST /customers/{customerId}/api-keys` | `@Access(CUSTOMER, customerId, WRITE, CUSTOMER_KEY)` |
| | `GET /customers/{customerId}/api-keys` | `@Access(CUSTOMER, customerId, READ, CUSTOMER_KEY)` |
| | `GET …/api-keys/{keyId}`, `GET …/events` | `@Access(API_KEY, keyId, READ, CUSTOMER_KEY)` |
| | `PUT …/api-keys/{keyId}`, `POST …/revoke` | `@Access(API_KEY, keyId, WRITE, CUSTOMER_KEY)` |
| `KeyInfoController` | `GET /whoami` | `@Unscoped(READ)`: describes only the calling key |
| | `GET /platform-keys` | `@PlatformOnly` |

A new controller gets its row in this table in the same change. The registry test makes that unavoidable.

## Lists, bodies and uploads

What the path can't carry, `AccessGuard` handles in the service or handler:

| Where | How |
|---|---|
| `CustomerService.list` | A tenant key gets a list of one, its own customer, from `AccessGuard.reach()`, which makes no database call. A name filter finds another customer's name as nothing |
| `ProjectService.list` | A project key gets its project only, from `reach().projectId()` |
| `PipelineStatusService` summary, active, runs | `AccessGuard.scope(null, projectId)`. `PipelineStatus.RunFilter` carries a `customerId` set only by `within(Scope)`, never from the request, and `PipelineStatusRepository` filters on it through `gata_projects.customer_id`, beside its project filter. A `documentId` resolves through `TenantResolver` first |
| `MetricsService.scope` | Checks the period first, then takes `AccessGuard.scope(customerId, projectId)` instead of the raw parameters, so every metrics query is narrowed in one place |
| `SearchController.search` | `requireProjects(request.projectIds(), READ)` before `SearchService.query`, so a foreign project reads as a missing one; an empty list still gets query's 400, and a null entry is 400. `SearchService` stays free of security, because it ranks and nothing else |
| `SearchController.evaluate` | `requireProjects` on every project id of the parsed evaluation set |
| `FeedbackImportService.sideload` | Takes a `Consumer<UUID>` that receives the bundle's project after the bundle is verified and validated, and before the transaction, so a refused bundle stores nothing. The controller passes `projectId -> guard.requireProject(projectId, WRITE)`. The sync path keeps `importBundle` with its sync-key project check |
| Profile ids in bodies and parameters | Ingestion settings candidates, document profile, question profile selection, question and extraction preview `profileId`: all go through the existing `requireVisible(profileId, customerId)`. Each call site gets a MockMvc case with another customer's profile id |

## Key administration API

Package `net.peaxy.gata.intake.security.keys`. `ApiKeyController` serves `/api/v1/customers/{customerId}/api-keys`. `ApiKeyService` enforces D4–D7 and depends only on the `ApiKeyAdminStore` interface, which `ApiKeyAdminRepository` implements, so its rules are unit-tested against an in-memory store.

| Endpoint | Annotation | Does |
|---|---|---|
| `POST /` `{title, description?, ownerContact, scope, projectId?, level, expiresAt?, allowedCidrs?, replacesKeyId?}` | `@Access(CUSTOMER, customerId, WRITE, CUSTOMER_KEY)` | 201 with `Location` and `Cache-Control: no-store`: the key text, shown only in this response, and the stored fields |
| `GET /` `?projectId=&state=ACTIVE\|DISABLED\|EXPIRED\|REVOKED&expiringWithin=P14D` | `@Access(CUSTOMER, customerId, READ, CUSTOMER_KEY)` | Every field except the hash, newest first; never the key. `expiringWithin` lists keys that are not revoked and expire within it, expired ones included |
| `GET /{keyId}` | `@Access(API_KEY, keyId, READ, CUSTOMER_KEY)` | One key |
| `PUT /{keyId}` `{title?, description?, ownerContact?, allowedCidrs?}` | `@Access(API_KEY, keyId, WRITE, CUSTOMER_KEY)` | A null field keeps its value, as for customers and projects. An empty description clears it; an empty list allows any address. 409 for a revoked key. A request that changes nothing writes no event |
| `POST /{keyId}/revoke` `{reason, note?}` | `@Access(API_KEY, keyId, WRITE, CUSTOMER_KEY)` | Revokes at once. Revoking an already revoked key is 200 with the existing revocation |
| `GET /{keyId}/events` `?limit=100` | `@Access(API_KEY, keyId, READ, CUSTOMER_KEY)` | The key's events, newest first, at most 1000 |

The `/{keyId}` endpoints are checked on the key, whose owner decides. The service then requires the key to belong to the customer in the path, so a mismatched pair is 404.

`KeyInfoController`:

| Endpoint | Annotation | Does |
|---|---|---|
| `GET /api/v1/whoami` | `@Unscoped(READ)` | The caller's scope, level, `keyRef`, customer, project, title, key prefix, expiry, and whether expiry is within `expiry-warning`. Tools check their key with it at startup |
| `GET /api/v1/platform-keys` | `@PlatformOnly` | The configured keys as `config[n]`, with their form (`sha256` or `plain`), the first 12 hex characters of the key's hash to match an entry of `deploy/.env`, last use (from `PLATFORM_USED`), and which of them made the request. Read only: they change through configuration |

Rules in `ApiKeyService.create`:

- **The creator is a platform key or a `Customer` `WRITE` key of the same customer.** The annotation enforces this, and the service repeats it so the rule holds for any caller of the service.
- **Scope:** a customer key may create `CUSTOMER` and `PROJECT` keys of its own customer. A `CUSTOMER` key carries no `projectId` (400). A `PROJECT` key's `projectId` is required and must be an active project of the customer in the path, or 404, for platform keys too. The database trigger checks it as well.
- **Level:** not above the creator's (403).
- **Expiry:** an explicit `expiresAt` must be in the future and no later than now plus `max-lifetime` (400), and for a stored creator no later than the creator's own expiry (403, because the caller asked for something its key may not grant). Without `expiresAt`, the key expires at now plus `default-lifetime`, cut to the creator's own expiry, because the caller asked for nothing in particular. Expiry is kept to whole seconds, so the stored value and the response are the same.
- **`replacesKeyId`** must be a key of the same customer, in any state, or 404. Creating the new key doesn't revoke the old one; the caller revokes it once its tools use the new key, with reason `ROTATED`.
- **`allowedCidrs`:** at most 32 ranges, address literals only, an invalid entry is 400. They are stored without duplicates in the form `AddressRange.cidr()` gives (host bits cleared, prefix always written), because the `cidr` type refuses an address with host bits set.
- **Title:** unique, case-insensitively, among the customer's keys that are not revoked. Checked first for a clear 409; the unique index decides races and is answered with the same 409.
- **Text fields** are stripped, and blank optional fields are stored as none. Titles are at most 200 characters, owner contacts 320, descriptions and revocation notes 2000.

Every change and its event are one statement: a data-modifying CTE changes the key and returns it, and the event is inserted from what it returned. So `CREATED`, `UPDATED` and `REVOKED` exist exactly when the change does, and a write that matches no row (a key revoked meanwhile) writes no event. Each event has the actor and the client address. Its details are the scope, level, expiry, project and replaced key for `CREATED`; the names of the changed fields and the new address list for `UPDATED`; the reason for `REVOKED`.

Errors: the sealed `ApiKeyException` is `Invalid` (400), `TitleTaken` (409) or `Revoked` (409), rendered by `ApiKeyExceptionHandler`. A missing or foreign key or project is `AccessException.NotFound`, and an escalation attempt `AccessException.Forbidden`, so they read like every other 404 and 403.

**Disabling an owner stops its keys without writing to them.** A key's state reads `DISABLED` while its customer or project is disabled, unless it is revoked or expired. Enabling makes exactly the keys that worked before work again. Sync keys are refused the same way.

**Deleting an owner revokes its keys.** `CustomerService.delete` and `ProjectService.delete` call `TenantKeyRevoker` in the transaction that soft deletes the owner. A customer's delete revokes all its API keys and its projects' sync keys; a project's delete revokes its project keys and sync keys. Each API key gets reason `OWNER_DELETED` and one `REVOKED` event naming the caller, the address and what was deleted. A revoke request cannot give that reason (400). A key created while the delete runs can stay unrevoked, so authentication also checks the owner.

Keys of a soft-deleted customer or project are left out of every read, as their owners are. Their rows and events stay in the tables until the owner is purged.

Scope, level, expiry and project can't be changed after creation. A key with different power is a new key, so a key's history always describes one set of permissions.

## Tests

| Test | What it proves |
|---|---|
| `ApiKeysTest` | Format, prefix, hash, entropy (no two of 10,000 generated keys equal) |
| `AccessPolicyTest` | Every cell of the access table, written as a parameterized table |
| `TenantResolverTest` (tag `integration`) | Against the stack's Postgres, in a transaction that is rolled back: every `ResourceType`'s query runs against the current schema and finds nothing for a missing id. Owners of the chain customer, project, upload source, document, version, run, chunk, and of an API key; a built-in question profile is `Shared` and a customer's own follows its customer. A soft-deleted project hides everything below it, its source included; a soft-deleted customer hides its projects, keys and profiles, never the built-ins |
| `AccessRegistryTest` | Every `/api/` handler has exactly one annotation, every `param` exists, every `@Unscoped` has a reason |
| `ApiKeyAuthenticatorTest` | The authentication rules without HTTP: configured keys by position, stored keys, refusals and their events, throttling, `last_used_at` resolution |
| `UnauthorizedTest` (`@WebMvcTest`) | Through the real filter chain and entry point: no header, a blank or malformed value, an unknown key, a revoked, an expired and a wrong-address key and a key of a soft-deleted customer all get the same 401 body and `WWW-Authenticate`; the known keys' refusals reach the event log and the unknown key's does not; an address-limited key works from its range; `Gata-Key-Expires` only within `expiry-warning`; platform use recorded as `config[n]` |
| `ApiKeyServiceTest` | Against an in-memory store: escalation rules (a level above the creator, a later expiry, another customer's project, a project key creating keys), default expiry cut to the creator's, title uniqueness, canonical address ranges, partial update and its event, idempotent revocation, a key through another customer's path, list filters, `whoami`, platform keys |
| `ApiKeyAdminRepositoryTest` (tag `integration`) | Each change writes exactly one event with it; update and revoke of a revoked key change nothing and write nothing; a duplicate live title is `TitleTaken`; a revoked key's title can be used again |
| `TenantDisableTest` (tag `integration`) | Disabling a project stops its keys only and enabling restores them; enabling a customer leaves a project disabled on its own disabled; the first reason stays |
| `TenantDeleteKeysTest` (tag `integration`) | Deleting a project ends its project and sync keys only; deleting a customer ends every key and records who did it; an unrevoked key of a deleted owner does not authenticate |
| `AccessMatrixTest` (`@WebMvcTest`) | One endpoint per annotation shape (project, child run, child document, customer, shared profile, unscoped list, platform-only, key administration), each called with a platform key and customer and project keys at both levels and of another customer, through the real filter chain, interceptor and exception handlers, with mocked services. Every cell of the access table; the `sha256:` platform key; a non-UUID id is a 400 problem detail; refusals name nothing outside the caller's reach |
| `DocumentParseOptionsAccessTest` (`@WebMvcTest`) | The parse-options endpoints with every kind of key: READ and WRITE on the project's document, 403 for READ keys on PUT and DELETE, 404 for a sibling project's and another customer's document |
| `DocumentSubjectAccessTest` (`@WebMvcTest`) | The subject endpoints with every kind of key, as the parse options |
| `DocumentFacetAccessTest` (`@WebMvcTest`) | A project's and a document's facets with every kind of key: reading needs READ, adding and reviewing WRITE (403 for READ keys), 404 for a sibling project's and another customer's |
| `TextLayerCheckAccessTest` (`@WebMvcTest`) | The text-layer check with every kind of key: READ on the project's document, 404 for a sibling project's and another customer's document |
| `SpacedClauseAccessTest` (`@WebMvcTest`) | A run's and a project's letter-spaced clauses and fragments with every kind of key: READ on the project's run and project, 404 for a sibling project's and another customer's; an unknown outcome is 400 |
| `SpacingDecisionAccessTest` (`@WebMvcTest`) | A project's spacing decisions and word candidates with every kind of key; deciding, reviewing and deleting need WRITE (403 for READ keys); 404 for a sibling project's and another customer's |
| `GarbledWordAccessTest` (`@WebMvcTest`) | A run's garbled words and a project's ranked documents with every kind of key: READ on the project's run and project, 404 for a sibling project's and another customer's |
| `TermAccessTest` (`@WebMvcTest`) | A run's terms and a project's glossary with every kind of key: READ on the project's run and project, 404 for a sibling project's and another customer's |
| `BaselineAccessTest` (`@WebMvcTest`) | A project's baselines with every kind of key: status needs READ, building and deleting WRITE, 404 for a sibling project's and another customer's; an unknown level is 400 and a running build 409 |
| `SearchBodyAccessTest` (`@WebMvcTest`) | One foreign or sibling project id in a search or an evaluation set refuses the request before the search service is called; a null id is 400; an empty list is left to `SearchService.query` |
| `FeedbackUploadAccessTest` | The sideload check: a bundle for another customer's project or a sibling project is 404 and a `READ` key 403, with nothing stored and the spooled file removed |
| `SchemaScopeTest` | `gata_api_keys` and `gata_api_key_events` carry `customer_id`, so they pass as tenant tables (tenancy readiness, R1) |

The `@WebMvcTest` classes share `AccessTestConfig`, which imports the security components a slice does not scan, and `TestKeys`, which is both the in-memory key store and the tenant resolver, so the slices need no database.

Not covered by a test of its own: a foreign `profileId` in the bodies that take one (ingestion settings candidates, document profile, question profile selection, question and extraction preview). Each call site goes through `requireVisible(profileId, customerId)`; a test needs those services with their repositories, so it belongs with their integration tests.

## Related documents and tools

- `claude/dev-runbook.md`: section 2 uses a platform key; section 12 covers `whoami`, creating customer and project keys, what 401, 403 and 404 mean, keys about to expire, revocation and events, and rotating stored and platform keys.
- `env.example`: `GATA_API_KEYS` with both entry forms, `GATA_KEYS_DEFAULT_LIFETIME` and `GATA_KEYS_MAX_LIFETIME`.
- `gata-in keys new-api-key`: prints a new `gpk_` platform key and its `sha256:` line (`claude/dev-runbook.md`, section 15).
- `claude/release-operations.md`: which keys the release, sync-key and feedback endpoints need.

## Guarantees

- A customer key manages its projects, uploads, syncs, searches and releases them, creates and revokes keys within D4–D6, and gets 404 for every id of another customer through every endpoint.
- A project key reaches only its project, never creates a key or a sync key, and gets 404 for sibling projects.
- A `READ` key gets 403 on every `WRITE` endpoint.
- No stored key reaches a `@PlatformOnly` endpoint.
- A revoked or expired key gets 401 on its next request, and the attempt appears in its events.
- `AccessRegistryTest` fails for an `/api/` handler without exactly one access annotation.
- Configured keys, plain or `sha256:`, still work everywhere, so `deploy/.env`, the scripts and the runbook work unchanged.
