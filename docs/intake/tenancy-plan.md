# Delete propagation and permission filtering

Plan for the items that close the intake prototype's lifecycle story. They build on [source-model.md](source-model.md) (retirement, purge), [release-format.md](../release-format.md) (full releases, sync API) and [release-operations.md](release-operations.md) (release tables, sync keys). API keys and tenant access are in [key-management-plan.md](key-management-plan.md).

| Item | State | Plan |
|---|---|---|
| Delete propagation | Retirement and purge exist in GATA-IN; full releases drop retired documents. A withdrawn release cannot reach an install that already loaded it | Build now: steps 1–3 |
| Permission filtering | Decided: the project is the access boundary, GATA-CHAT owns users and roles. `source_metadata` keeps the connectors' permission data. No connector that reports permissions exists yet | Defer to the Confluence connector: step 4 defines what it adds |

## Delete propagation

Inside GATA-IN deletes are complete: a document missing from its source, retired by hand, or under a deleted source is retired; retired documents leave search at once and are absent from every later release, which is a full snapshot. GATA-CHAT replaces its whole store on each load, so a retired document disappears from an install when the next release loads. Tombstones are needed only for delta releases, which are not planned.

What is missing is the urgent case: a document that must leave installs **now** (wrong customer, a marking error, a legal hold). Retiring a release today only hides it from the list, so an install that already loaded it keeps serving it and cannot tell.

### Step 1. Recall

- `gata_releases.retire_reason`: `SUPERSEDED` (the normal retire) or `RECALLED`, with `recall_note`. `POST /api/v1/releases/{id}/recall` `{note}` retires a published release with reason `RECALLED`. Access: `@Access(RELEASE, id, WRITE)`, with its row added to the endpoint table in [key-management-plan.md](key-management-plan.md).
- Sync API: `GET …/releases` gains `?includeWithdrawn=true`, which adds retired releases with `status` (`RETIRED`) and `retireReason`; their manifest and package stay unavailable. A separate flag rather than a changed default, so clients written to section 9 as it stands keep working; the format document gets the new fields under section 10's additive rule.
- `ReleaseSource` gains `withdrawn()`; `HttpReleaseSource` implements it from the list, `DirectoryReleaseSource` from a `withdrawn.json` an operator drops into the folder (`{releaseId, reason, note}` entries), so air-gapped installs can be recalled too.
- Format section 8 gets step 0 of each poll: when the serving release is `RECALLED`, switch to the newest loaded release that is not withdrawn, or stop answering for the project and raise an alert when there is none. `SUPERSEDED` changes nothing until a newer release loads.

### Step 2. Finding what to recall

- `GET /api/v1/documents/{id}/releases`: releases that include the document (from `gata_release_documents`), with status and channel. Access: `@Access(DOCUMENT, id, READ)`.
- Runbook entry in [release-operations.md](release-operations.md): retire the document, build and publish a release, recall every live release the query lists, then purge the document if its content must not stay in GATA-IN.

Purge of a document stays refused while a live release pins its runs (the existing trigger), so a recall always comes before a purge. Feedback already imported for a recalled release keeps its stored results (document id, version, ordinal, `embedSha256`) after the purge; it no longer joins to chunks.

### Step 3. Align the source-model and release-format documents

[source-model.md](source-model.md) section 9 says the manifest records `kind: FULL` and that each released document carries source type and name, `external_id` and SHA-256; [release-format.md](../release-format.md) has neither. Decide once and make both documents say the same: add `kind` (`FULL`) to the manifest now, while the format is 1.0.0 and no GATA-CHAT exists, so a later delta release is a new value rather than a new field. Add `sourceType` and `externalId` to `documents.ndjson` too, or remove them from section 9.

**Tests:** recall over sync (`includeWithdrawn` lists it, manifest and package 404); `ReferenceLoaderTest` loads r1 and r2, recalls r2 and falls back to r1; recall through `withdrawn.json`; `GET /documents/{id}/releases` after two builds.

## Permission filtering

### Step 4. With the Confluence connector

Nothing is built now. The decision stands: the project is the boundary, and a source whose items need different access is split into several projects. What the first connector with permissions adds, so the split is checked rather than trusted:

- The connector writes a normalized `access` object into `source_metadata` beside the raw data: `restricted` (boolean) and `principalsSha256` (hash of the sorted users and groups that may read the item).
- The source records its baseline (the principals of its root: the space, the shared drive).
- A sync counts items whose access differs from the baseline in a new `access_mismatch` count, lists them in `failures`, and, with `config.onAccessMismatch: EXCLUDE`, does not ingest them. Default `REPORT`.
- Releases still carry no permission data. If GATA-CHAT later filters per item, the format gains an optional field under section 10.

## Order and size

| Order | Work | Days |
|---|---|---|
| 1 | Step 3: format alignment (small, and cheapest before GATA-CHAT exists) | 0.5 |
| 2 | Steps 1–2: recall, sync API flag, client fallback, runbook | 2 |
| — | Step 4: with the Confluence connector | — |

## Done when

- A recalled release makes a synced install and a sideloaded install fall back to the previous release on their next poll.
- `GET /documents/{id}/releases` lists every live release that must be recalled before the document can be purged.
