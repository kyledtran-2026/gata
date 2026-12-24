# Disabling customers and projects, and keys of deleted ones: plan

A platform operator can disable a customer, and a customer can disable a project, without deleting anything: their keys stop working, their ingestion pauses, and enabling puts everything back. Deleting a customer or project ends its keys for good.

Status: done. Unit and integration tests pass with Maven, and the build is deployed and tested.

## What the code did before stage 1

| Case | Behavior |
|---|---|
| API key of a deleted customer or project | Already 401: `ApiKeyRepository.findByHash` skips deleted owners. The rows stay, not revoked |
| **Sync key of a deleted customer or project** | **Still works.** `SyncKeyRepository.findActive` checks only `revoked_at`, and `SyncController` and `ReleaseRepository.listPublished` do not check the project, so an install can still list and download published releases |
| **Runs of a deleted customer or project** | **Still processed.** `RunRepository.claim` and `admit` do not look at the owner |
| Scheduled syncs of a deleted project | Still claimed by `SourceRepository.claimDue`; they fail later, when the project is looked up |

Stages 1 and 3 close these gaps.

## Decisions

| # | Topic | Decision | Reason |
|---|---|---|---|
| T1 | Keys on delete | API keys and sync keys are **revoked** in the transaction that deletes the owner, API keys with reason `OWNER_DELETED`. The rows go when the customer or project is purged (`ON DELETE CASCADE`) | Deleting the row also deletes its events: who created the key, and whether it is still being tried. Deleted owners' keys are in no list either way |
| T2 | Scope of delete | The same for deleting a project: its project keys and sync keys | Otherwise the same gap stays one level down |
| T3 | Keys of a disabled owner | Keys follow their owner: a key works only while its customer, and for a project or sync key its project, is enabled. Nothing is written to the key | Enabling restores exactly the keys that worked before; a key revoked earlier stays revoked. Writing a flag to every key would lose that difference |
| T4 | Stored state | `disabled_at`, `disabled_by`, `disabled_note` on `gata_customers` and `gata_projects`; NULL means enabled | Same form as `deleted_at` and `revoked_at`, and it answers when, who and why |
| T5 | Customer over project | Disabling a customer does not change its projects' rows. A project is usable when both are enabled | Enabling the customer leaves a project that was disabled on its own disabled |
| T6 | Who | Customer: `@PlatformOnly`, as `PUT` and `DELETE`. Project: `@Access(PROJECT, WRITE, CUSTOMER_KEY)`, as `DELETE` | A customer cannot enable itself, nor a project key its own project |
| T7 | Refused keys | The same 401 as every refused key, with the event `REFUSED_DISABLED` | A caller does not learn why; an operator does |
| T8 | Other keys on a disabled project (platform, or the customer's when only the project is disabled) | Reads work. Writes get 409 "Project ... is disabled", except enable, delete, revoking keys, and retiring a release | An upload to a paused project would only queue. Stopping things must stay possible |
| T9 | Ingestion | No new step starts. A step already running finishes. Enabling continues each run from where it stopped | Cancelling a parse or model call halfway only wastes it |
| T10 | Lanes | A disabled project's run gives up its lane slot | With one slot in a lane, a paused run that kept it would stop every other project |

## Stage 1: keys end with their owner

| File | Change |
|---|---|
| `V1_25__owner_deleted_keys.sql` | `OWNER_DELETED` in `gata_api_keys_reason_ck`; revokes the keys and sync keys of owners already deleted (`revoked_by` `migration V1_25`), with an event per API key; comments; runs twice |
| `RevokeReason` | `OWNER_DELETED`, with label and description. `POST .../revoke` refuses it (400): only a delete sets it |
| `ApiKeyAdminStore`, `ApiKeyAdminRepository` | `revokeOwned(customerId, projectId, event)`: one statement that revokes every live key and writes one `REVOKED` event per key |
| `SyncKeyRepository` | `revokeOwned`; `findActive` joins project and customer and requires both not deleted |
| `ApiKeyRepository.findByHash`, `StoredKey`, `OwnerState` | Returns the key with an owner state (`LIVE`, `DELETED`) instead of hiding it, so a try with a deleted owner's key is recorded as `REFUSED_REVOKED` |
| `TenantKeyRevoker` | Calls both `revokeOwned` methods; `MANDATORY` transaction |
| `CustomerService.delete`, `ProjectService.delete` | Call it in the transaction of the soft delete; the controllers pass the client address |

- Checked here: the changed main classes compiled against stand-ins for Spring; `ApiKeyAuthenticatorTest` and `ApiKeyServiceTest` run with a stand-in for JUnit; the repositories' and `TenantKeyRevoker`'s SQL run on Postgres 16; V1_25 run twice over keys of deleted and live owners. Not run here: Maven, Spring, JPA, the web and integration tests.
- Done when the build passes and, after `DELETE /customers/{id}`, the customer's API keys and sync keys all answer 401, a try is recorded in `gata_api_key_events`, and another customer's keys still work. The events of a deleted customer's keys are read with SQL: the API answers 404 for them, as for the customer.

## Stage 2: disable and enable, keys and API

| File | Change |
|---|---|
| `V1_26__tenant_disable.sql` | The three columns on both tables with a check that `disabled_by` is set exactly when `disabled_at` is; `REFUSED_DISABLED` in `gata_api_key_events_event_ck`; comments; runs twice |
| `TenantEntity` | `disable(at, by, note)`, `enable()` |
| `CustomerController`, `ProjectController` | `POST /{id}/disable` `{"note": "..."}` and `POST /{id}/enable`; 200 with the resource. Repeating either changes nothing |
| `TenantResponses` | `state`, `disabledAt`, `disabledNote` |
| `TenantState` (`@Catalogued`, API only) | `ENABLED`, `DISABLED`, and for a project `CUSTOMER_DISABLED` |
| `OwnerState`, `ApiKeyAuthenticator`, `KeyEvent` | `DISABLED`. Refuses when the customer or the key's project is disabled; `REFUSED_DISABLED`, throttled |
| `KeyState`, key list filter | `DISABLED`, after `REVOKED` and `EXPIRED`, so lists show why a key does not work |
| `SyncKeyRepository.findActive` | Also requires both enabled |
| `@Access`, `AccessRules`, `AccessGuard`, `AccessException` | A `WRITE` on a resource of a disabled owner is `Disabled` (409) unless the annotation says `whileDisabled = true` (T8). One check for every endpoint |

Uploads whose project is in the body (`POST /feedback`) go through `AccessGuard.requireProject`, so the same check covers them.

`Customer` and `Project` are `@DynamicUpdate`: a rename that read the row before it was disabled or deleted writes only the name, not the old state.

Checked here: the changed classes compiled against stand-ins, except `SyncKeyController`, `ReleaseController` and `ApiKeyController`, where only an annotation value changed; `AccessGuardTest`, `AccessRulesTest`, `ApiKeyAuthenticatorTest` and `ApiKeyServiceTest` run; the key, sync key and resolver SQL run on Postgres 16 through disabling and enabling; V1_26 run twice. Not run here: Maven, Spring, JPA, the web and integration tests.

Tests: authenticator cases per owner state; a customer disabled and enabled with one key revoked before and one project disabled on its own; `AccessMatrixTest` with a disabled project; both migrations run twice; sync key 401 while disabled.

Done when a disabled customer's keys get 401, enabling restores the same keys, and an upload with a platform key to a disabled project gets 409.

## Stage 3: ingestion pauses

| File | Change |
|---|---|
| `R__views.sql` | `v_gata_live_projects`: projects neither deleted nor disabled, whose customer is neither. The one definition the queries below use |
| `RunRepository.claim`, `admit` | Only runs of live projects. `admit`, under its advisory lock and before counting, frees the slots of runs of other projects that no worker holds (T10) |
| `RunQueue` | The same condition, so queue positions match what the worker does |
| `SourceRepository.claimDue`, `claim` | Only live projects. `next_sync_at` is kept, so an overdue sync runs soon after enabling |
| `LearningSessionRepository.claim` | Only live projects |
| `gata_run_status`, `runState` | State `DISABLED` for a run of a disabled project that would otherwise be `QUEUED`, `RETRY_WAIT`, or `RUNNING` with an expired lease. A step still running stays `RUNNING`; a held run stays `HELD`, because enabling does not release it. Runs of deleted projects are left out of the view |
| `GET /pipeline/summary` | `disabled` per step, beside `queued`, `retryWait` and `held` |

*Why free the slot in `admit`:* a run can stop being served in several ways (step done, retry, service pause, lost lease). `admit` is the only place that needs the slot, so one rule there covers them all.

`R__views.sql` is repeatable, so stage 3 has no versioned migration.

Tests: `DisabledProjectWorkTest` (tag `integration`): a running step finishes, its run stops, another project's run takes the lane's only slot, and after enabling the run goes on at its next step; a disabled or deleted customer or project; a run whose worker died while disabled; an overdue sync and a learning analysis wait for enabling. `PipelineStatusServiceTest` counts `disabled`.

Checked here: all migrations and `R__views.sql` (twice) on Postgres 16 with pgvector; `DisabledProjectWorkTest`'s five tests against that schema with stand-ins for Spring and JUnit, and two of them failing when the slot release is taken out; queue positions, status counts and derived states. Not run here: Maven, Spring, `PipelineStatusServiceTest`.

Done when disabling a project during an ingestion finishes the running step, another project's document takes the lane, and enabling completes the first document.

## History of changes

`gata_tenant_events` keeps who disabled, enabled or deleted a customer or project, when, from which address, and the note given when disabling. The columns on the customer and project hold only the current state.

| File | Change |
|---|---|
| `V1_27__tenant_events.sql` | The table, a trigger that refuses updates, indexes, comments; events for customers and projects already disabled or deleted, as far as their rows tell (a deletion has no key); runs twice |
| `TenantEvent` (`@Catalogued`) | `DISABLED`, `ENABLED`, `DELETED` |
| `TenantEventRepository` | `record` (`MANDATORY`: in the transaction of the change) and `list` |
| `CustomerService`, `ProjectService` | One event per change. A repeated disable or enable changes nothing and records nothing; the row is locked, so two requests at once make one event |
| `GET /customers/{customerId}/events` | The customer's events and its projects', deleted projects included; platform key or customer key |
| `GET /customers/events?customerId=` | Every customer's, or a deleted customer's; platform key |

- Deleting a customer records one event for it, none for the projects deleted with it.
- Events survive a delete. They go only when the customer or project is purged.

Tests: `TenantDisableTest` (one event per change, readable after the delete, no updates) and `AccessMatrixTest` (who reads the history). Checked here: V1_27 run twice on Postgres 16; both services, with stand-ins for Spring and JPA, writing and reading events there.

## Stage 4: documents

`claude/key-management-plan.md` (endpoint rows, events, reasons, key states), `claude/enums.md`, `claude/ui-api-notes.md` (enable and disable, 409 on writes, the states to show), `claude/release-operations.md` (sync keys of a disabled project), `claude/tenancy-readiness.md` (R6: claims use `v_gata_live_projects`), `claude/llm-lane-plan.md` (the lane slot), `claude/source-model.md` (syncs), `claude/dev-runbook.md`.

## Limits

- The history does not cover creating or renaming a customer or project, or settings.
- A source sync or learning analysis already running when its project is disabled finishes. Documents the sync brings in wait until the project is enabled.
- Disabling stops new downloads. It does not reach a release a GATA-CHAT install has already loaded.
- A release build already running when its project is disabled finishes. It cannot be published until the project is enabled.
- With `gata.tenancy.single-customer=true`, a disabled customer still counts as the one customer.
- If Keycloak sign-in is in the build, `KeycloakPrincipalConverter` needs the same owner check as stage 2, so a person of a disabled customer is refused too.
