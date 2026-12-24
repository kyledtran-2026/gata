# Tenancy readiness

GATA-IN runs as **one deployment per customer**: its own application, database and buckets. Isolation between customers comes from the deployment boundary. Inside a deployment, customer and project API keys with `READ` or `WRITE` access limit each caller to its customer or project (`claude/key-management-plan.md`). Configured platform keys in `gata.security.api-keys` reach everything in their deployment.

Shared tenancy, with several customers in one deployment, remains a supported future option. The key management plan already gives it scoped keys, `ApiPrincipal`, `AccessInterceptor`, `TenantResolver` and `AccessRegistryTest`. The two models can run side by side on the same build. Large or regulated customers get their own deployment, and small ones share one.

This document lists the rules that keep shared tenancy a small change rather than a rewrite. They apply to every new table, endpoint, service and job in GATA-IN. Code review checks them, and the tests in [Checks](#checks) enforce the ones a machine can see.

## Terms

| Term | Meaning | Examples |
|---|---|---|
| **Tenant root** | The tenant tables themselves | `gata_customers`, `gata_projects` |
| **Tenant table** | Holds one customer's or one project's data and carries `customer_id` or `project_id` | `gata_documents`, `gata_sources`, `gata_releases`, `gata_export_jobs`, sync keys, `gata_api_keys`, `gata_api_key_events`, `gata_tenant_events`, `gata_learning_sessions` |
| **Child table** | Holds tenant data and reaches its tenant through a parent foreign key | `gata_document_versions` → `gata_documents`, `gata_ingestion_runs` → versions, chunks, images, embeddings → runs, `gata_learning_samples` and `gata_learning_proposals` → sessions |
| **Platform table** | Shared by every tenant of a deployment; has no tenant | `gata_doctypes`, `gata_ingestion_steps`, `gata_map_ingestion_steps`, embedding spaces, app config, `gata_service_status`, `gata_service_pauses` |
| **Customer-or-shared table** | `customer_id` is nullable. NULL means built-in and visible to every customer; a value means that customer's own | Extraction profiles, question profiles |

## Rules

### R1. Every tenant row resolves to its tenant in one indexed query

A table that holds tenant data is a tenant table or a child table, never neither.

- **A table addressed by its own id in a URL** (`/sources/{id}`, `/releases/{id}`) or claimed by a worker carries `project_id` (or `customer_id` when it belongs to the customer as a whole) as a NOT NULL foreign key with `ON DELETE CASCADE`.
- **A child table** references its parent with `ON DELETE CASCADE`. The path to a tenant column may join through primary keys (a run resolves through version → document → project), but it never goes through a non-indexed column or a JSONB field.
- **A platform table** is a deliberate decision. Its migration comment says why it is shared.
- **A customer-or-shared table** uses nullable `customer_id`. The lookup orders the customer's own rows before built-ins of the same name, as `QuestionProfileService.latestVisible` and `requireVisible` do.

*Why:* `TenantResolver` maps each resource type to `(customer_id, project_id)` with one SQL statement. A table that can't be resolved that way can't be protected without restructuring it.

### R2. Scope is always explicit

Code never assumes there is only one customer or one project.

```java
// Not allowed: correct only while the deployment has one customer.
UUID customerId = customers.findAll().getFirst().getId();
List<DocumentRow> docs = documents.findAll();

@Value("${gata.default-customer-id}") UUID customerId;   // a configured "the customer"

// Required: the caller names the scope, and the service checks that it exists.
public List<DocumentRow> documents(UUID projectId) {
    requireActiveProject(projectId);
    return repository.findByProject(projectId);
}
```

- **Services take `projectId` or `customerId` as parameters.** They don't look scope up from configuration or from "the only row."
- **Queries filter by tenant.** A repository method that reads tenant data has a `project_id` or `customer_id` predicate, unless it reads by a resource id that R1 resolves.
- **Search and evaluation take a required, non-empty list of project ids.** `SearchService.query` already refuses an empty list with `SearchException.Invalid`. "All projects" is never a default.
- **A cross-tenant result is an operator view.** Pipeline summaries, active attempts and metrics accept optional `customerId` and `projectId` filters. Without them they cover the whole deployment, and that is the only form shared tenancy later restricts.

*Why:* a single-customer deployment hides scope bugs because every query happens to return the right rows. Those bugs only show up the day a second customer shares the database.

### R3. Resources are addressed by id in the path

- Project-level operations live under `/api/v1/projects/{projectId}/…` and customer-level ones under `/api/v1/customers/{customerId}/…`.
- A resource with its own id uses `/{resource}/{id}` (`/documents/{documentId}`, `/runs/{runId}`, `/releases/{releaseId}`). R1 resolves it to its tenant.
- A request body may name more projects (search, evaluate), but never the only scope of an operation that a path variable could carry.
- A list endpoint takes its scope as a path variable or as optional `customerId`/`projectId` query parameters, as `MetricsController.ScopeParams` does.

*Why:* `AccessInterceptor` reads path variables before the handler runs. Endpoints that follow this pattern only need an `@Access` annotation. Endpoints that don't become `@Unscoped` special cases in `AccessGuard`.

### R4. Object keys start with the customer and project

All keys are built by `ObjectKeys`, whose layout begins `{customer}/{project}/…`. The source inbox uses one folder per customer and project in its own bucket (`claude/source-model.md`).

- **New object types are added to `ObjectKeys`** under `projectPrefix` or `customerPrefix`. No key is concatenated elsewhere.
- **Platform objects** (release signing material, if it is ever stored) go under a fixed top-level prefix that can never be a customer `object_name`. Customer names always end with eight hex characters of the id.

*Why:* per-tenant bucket policies, a tenant export, and the purge of a tenant are then each one prefix operation.

### R5. The caller is identified in one place

`ApiKeyAuthenticationFilter` sets an `ApiPrincipal` (`Platform`, `Customer` or `Project`) in the `SecurityContext`. Code that needs to know the caller reads it through `CurrentCaller` and nowhere else. Access decisions go through `AccessPolicy.decide`, called by `AccessInterceptor` for annotated endpoints and by `AccessGuard` for lists and bodies (`claude/key-management-plan.md`, *Authentication* and *Authorization framework*).

- **Workers and schedulers never call `CurrentCaller`.** Their scope comes from the row they claimed (a run, a source, an export job), never from a request that started them.
- **The sync API keeps its own `SyncPrincipal`** and its own filter chain. Neither principal type is ever accepted where the other is expected.
- **Every new endpoint gets exactly one access annotation** (`@Access`, `@PlatformOnly` or `@Unscoped` with a reason) and its row in the key management plan's endpoint table. `AccessRegistryTest` fails the build otherwise.
- **No access check outside `AccessPolicy`.** Services don't compare customer or project ids against the caller themselves; they call `AccessGuard`.

*Why:* `ApiPrincipal`, `Owner` and the policy are sealed and switched exhaustively, so a new scope or owner kind fails to compile until every decision handles it, and every check is covered by the policy's tests.

### R6. Shared capacity has one control point

In a shared deployment, one customer's large ingest must not starve another's. Work is picked in exactly these places:

| Work | Claim | Limit |
|---|---|---|
| Pipeline runs | `RunRepository.claim` (`FOR UPDATE SKIP LOCKED`, ordered by `next_attempt_at`) | Per-step slots in `IngestionWorker`, MinerU load tracking |
| Runs entering a lane | `RunRepository.admit` (advisory lock per lane, ordered by `created, id`) | `gata.worker.lanes.<name>.capacity` |
| Steps of a paused service | — | `ServiceMonitor.blockedSteps`, from `gata_service_status` |
| Source syncs | `SourceRepository.claimDue` | `gata.sources` scheduler settings |
| Learning analyses | `LearningSessionRepository.claim` (`FOR UPDATE SKIP LOCKED`, one `ANALYZING` session per claim, with a lease) | One analysis at a time per instance (`LearningJobRunner`); its chat calls go through `ModelServerLimiter` |
| Chat and vision calls | — | `ModelServerLimiter`, one per server URL (`gata.llm.chat` and `gata.llm.vision` `max-concurrent-calls`) |

- **New background work** claims rows through a single repository method with `SKIP LOCKED` and a lease, like the claims above. It never polls from several places.
- **Every claim takes only rows of live projects**, read from the view `v_gata_live_projects`: neither the project nor its customer is deleted or disabled. A disabled project's rows stay as they are and are claimed again once it is enabled.
- **New calls to a shared service** (LLM, embedding, MinerU) go through the existing client and limiter for that service.

*Why:* per-customer fairness, for example round-robin by `customer_id` in the claim and admission queries or a per-customer slot limit, then goes in one query and one limiter.

### R7. Logs and metrics carry the tenant

- **Worker log lines for a run** put `customerId`, `projectId` and `runId` in the MDC for the duration of the step. Request logs carry `keyRef` (key management plan, *Authentication*).
- **Metrics** keep the `customerId`/`projectId` dimensions they have today (`claude/metrics.md`). New metrics add them where the data has a tenant.

*Why:* in a shared deployment, operators have to answer "whose run is this" from a log line alone.

## Platform-wide by decision

These stay shared in a shared deployment. A customer who needs one of them separate gets its own deployment.

| Resource | Why it is shared |
|---|---|
| Embedding spaces | One `ACTIVE` space per instance. A release records its space, and cross-project search needs one vector space. Per-customer models mean per-customer deployments. |
| Release signing key | Configuration, so no API call can create or replace it. GATA-CHAT trusts one key per GATA-IN deployment. |
| Built-in extraction and question profiles | Shipped with the build and readable by every customer. Customers add their own beside them (customer-or-shared tables). |
| Doc types and step lists | Part of the build, not tenant data. |
| LLM, embedding and MinerU servers | Stateless. Documents pass through them and are not stored. Contracts that forbid shared inference are met with dedicated servers, which only changes configuration. |
| Lanes and service pauses | Capacity of the shared servers. A paused service pauses every tenant's steps that need it; `GET /services` and `GET /lanes` are platform-only, and a project sees only its own runs in `GET /projects/{projectId}/ingestion`. |

## Single-customer guard

`gata.tenancy.single-customer` (default `false`) makes `CustomerService.create` refuse a second active customer with 409. Production per-customer deployments set it to `true` in `deploy/.env`. It only refuses. It never resolves "the customer," which R2 forbids.

## Checks

### `SchemaScopeTest`

An integration test (tag `integration`) against the stack's Postgres, after Flyway. It fails when a table has neither `customer_id` nor `project_id` and is not listed as a tenant root, a child table or a platform table. It also fails when a listed table no longer exists or a child table has lost its parent column, so the lists stay current. Every entry is a decision someone made in a reviewed change.

```java
package net.peaxy.gata.intake.tenant;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/** R1 of claude/tenancy-readiness.md: every table resolves to its tenant, or is shared on purpose. */
@Tag("integration")
@SpringBootTest
class SchemaScopeTest {

    private static final Set<String> TENANT_ROOTS = Set.of("gata_customers");

    /** Shared by every tenant of a deployment. Each entry is a decision; see "Platform-wide by decision". */
    private static final Set<String> PLATFORM = Set.of(
            "gata_doctypes", "gata_ingestion_steps", "gata_map_ingestion_steps"
            /* embedding spaces, app config, ... : add each with its reason in the migration comment */);

    /** Child table -> the column that references its parent. */
    private static final Map<String, String> CHILDREN = Map.of(
            "gata_document_versions", "document_id",
            "gata_ingestion_runs", "version_id",
            "gata_ingestion_step_log", "run_id",
            "gata_learning_samples", "session_id",
            "gata_learning_proposals", "session_id"
            /* run-scoped Phase 2 tables -> run_id, ... */);

    @Autowired
    JdbcClient jdbc;

    @Test
    void everyTableResolvesToItsTenant() {
        Map<String, Set<String>> columns = columnsByTable();

        List<String> unscoped = columns.entrySet().stream()
                .filter(t -> !t.getValue().contains("customer_id") && !t.getValue().contains("project_id"))
                .map(Map.Entry::getKey)
                .filter(t -> !TENANT_ROOTS.contains(t) && !PLATFORM.contains(t) && !CHILDREN.containsKey(t))
                .toList();
        assertThat(unscoped)
                .as("Tables with no tenant column: add customer_id or project_id, or list them as child or platform")
                .isEmpty();

        CHILDREN.forEach((table, parent) -> assertThat(columns.get(table))
                .as("%s must exist and keep its parent column %s", table, parent)
                .isNotNull()
                .contains(parent));
        assertThat(columns.keySet()).as("Listed tables must still exist").containsAll(PLATFORM).containsAll(TENANT_ROOTS);
    }

    private Map<String, Set<String>> columnsByTable() {
        Map<String, Set<String>> byTable = new TreeMap<>();
        jdbc.sql("""
                        SELECT c.table_name, c.column_name
                        FROM information_schema.columns c
                        JOIN information_schema.tables t
                          ON t.table_schema = c.table_schema AND t.table_name = c.table_name
                        WHERE c.table_schema = current_schema()
                          AND t.table_type = 'BASE TABLE'
                          AND c.table_name LIKE 'gata\\_%'
                        """)
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getString(2)))
                .list()
                .forEach(e -> byTable.computeIfAbsent(e.getKey(), k -> new TreeSet<>()).add(e.getValue()));
        return byTable;
    }
}
```

The `gata\_` pattern escapes the underscore, so only GATA's tables are checked, not Flyway's history table. Views are excluded because they don't own data.

### Access tests

- `AccessRegistryTest` fails the build when an `/api/` handler has no access annotation or more than one, when an `@Access` names a path variable the mapping lacks, or when an `@Unscoped` has no reason (R3, R5).
- `TenantResolverTest` (tag `integration`) runs every resource type's owner query against the current schema, so a table that stops resolving to its tenant fails (R1).
- `AccessMatrixTest` calls one endpoint of each annotation shape with platform, customer and project keys at both levels and with another customer's key, through the real filter chain and interceptor (R5).

The full list is in `claude/key-management-plan.md`, *Tests*.

### ArchUnit rules in `ModuleBoundaryTest`

- Only `net.peaxy.gata.intake.security` reads `SecurityContextHolder` (R5).
- Classes in worker and scheduler packages don't depend on `CurrentCaller` (R5).
- Only `ObjectKeys` is used to build object keys under GATA's bucket. Repositories and step handlers don't concatenate `"/"` paths themselves; review covers the cases a rule can't see (R4).

### Review checklist

For each change that adds a table, endpoint, service method or job:

- [ ] New table: tenant, child or platform? Is it listed in `SchemaScopeTest` if it isn't a tenant table? (R1)
- [ ] No lookup of "the" customer or project, no tenant-less query over tenant data, no "all projects" default (R2)
- [ ] Scope in the path, or in optional `customerId`/`projectId` filters (R3)
- [ ] Object keys from `ObjectKeys` under a customer or project prefix (R4)
- [ ] Caller only through `CurrentCaller`; nothing in a worker depends on a request (R5)
- [ ] Background work claimed in one repository method, only for `v_gata_live_projects`; shared services called through their limiter (R6)
- [ ] Worker logs carry `customerId`, `projectId` and `runId` (R7)

## What shared tenancy adds

Customer and project keys already confine every caller to its customer (`claude/key-management-plan.md`). When a deployment first holds two customers, the remaining work is:

1. Per-customer fairness in `RunRepository.claim`, `RunRepository.admit`, `SourceRepository.claimDue` and `LearningSessionRepository.claim` (R6): today a lane admits by upload time, so one customer's large upload fills the lane queue ahead of another's. About 1 day.
2. `gata.tenancy.single-customer` set to `false` for that deployment.

Each rule above that has been followed removes a cleanup task from that list.
