# GATA sources

A **source** is where a project's documents come from: files uploaded through the API, files placed in the project's folder of the source inbox bucket, and later Confluence, Google Drive and Jira. Every document belongs to exactly one source and is identified within it by the source's own id for the item. Upload and sync share one ingest path, so versions, runs and the pipeline do not depend on where a file came from.

## 1. Identity

A document is identified by `(source_id, external_id)`.

| Source type | `external_id` | Title |
|---|---|---|
| `UPLOAD` | Filename, lowercased | Filename as last uploaded |
| `OBJECT_STORE` | Object key below the source's inbox folder | Last segment of the key |
| `CONFLUENCE` | Page id, or attachment id | Page title, or attachment filename |
| `GDRIVE` | File id | File name |
| `JIRA` | Issue key | `KEY: summary` |

- Each project has one `UPLOAD` source, created the first time a file is uploaded to it. Uploading a file with the same name, in any letter case, reaches the same document, as before.
- The **title** (`original_filename`) follows the source and may change, for example when a Drive file is renamed. Two documents in a project may have the same title if they come from different sources.
- `object_name` is derived from the title when the document is created and never changes, so object store keys stay valid across renames. Collisions get the usual numeric suffix.
- `file_ext` is the type of the latest version. Each run copies its step list from the type of its version when it is created, so an item whose type changes (a `.doc` replaced by a `.pdf` of the same name in Drive) is processed with the new type's steps.

## 2. Change detection

Two checks, in order:

1. **Version token.** Every connector reports a token that changes whenever the item changes: an object's ETag and size, a Drive `version`, a Confluence version number, or a Jira `updated` timestamp. It comes from the listing, so reading it costs nothing. If the token equals the one stored on the document, the item is skipped **without downloading it**.
2. **Content hash.** A changed token leads to a download. The SHA-256 then decides as it does for uploads (`UploadDecision`): a different hash creates a new version and run; the same hash creates nothing and only records the new token.

The token is stored on the document (latest seen) and on each version (the token of the source revision the version came from), so a run can be traced back to the source revision it processed.

## 3. Source record

What GATA keeps about an item's origin:

| Field | Where | In a release |
|---|---|---|
| `source_url` | document | yes: the citation link GATA-CHAT shows |
| `source_path` | document | yes: folder path or page breadcrumb, for citations |
| `title` | document | yes |
| `parent_document_id` | document | yes |
| `version_token` | document and version | yes |
| `source_modified_at` | version | yes |
| `source_metadata` | version (JSONB) | **no** |

`source_metadata` holds what the connector returns beyond the fields above: permissions, labels, owners, handling markings, custom fields. It is kept so that features that need it (permission filtering, markings) can be added without a schema change and without fetching every item again. It stays in GATA-IN until such a feature defines what a release carries.

Access control is per project: GATA-CHAT decides which users may query which projects. A source whose items need different access (a Confluence space with restricted pages) is split into several projects at intake.

### Attachments

A Confluence attachment, or a file attached to a Jira issue, is a document of its own with `parent_document_id` set to its page or issue. The connector lists it after its parent with `parentExternalId`. A child follows its parent's lifecycle: retiring the parent retires its children, and a child is retired when its parent is.

## 4. Item types

Connectors deliver every item as a file of a type GATA already processes, with its extension and content type, so the pipeline needs no knowledge of the source.

| Source | Item | Delivered as | Steps |
|---|---|---|---|
| Inbox bucket | Any supported file | The object itself | By extension |
| Google Drive | Uploaded file | The file itself | By extension |
| Google Drive | Google Doc / Slides / Sheet | Exported `.docx` / `.pptx` / `.xlsx` | MinerU, or step 21 for `.xlsx` |
| Confluence | Page | Rendered `.html` | MinerU |
| Confluence | Attachment | The file itself | By extension |
| Jira | Issue | `.md` rendered by the connector: summary, fields, description, comments in order | Step 21 |
| Jira | Attachment | The file itself | By extension |

The content type is still checked against `gata_doctypes`; an item whose type is not accepted is counted as failed in the sync, with the reason.

## 5. Lifecycle

`gata_documents.status` is `ACTIVE` or `RETIRED`.

| Event | Effect |
|---|---|
| Missing from a complete listing of its source | Retired, reason `MISSING` |
| `POST /documents/{id}/retire` | Retired, reason `MANUAL` (also when it was already retired for another reason) |
| Its source deleted | Retired, reason `MANUAL` |
| Parent retired | Retired, reason `PARENT` |
| Listed again after `MISSING` or `PARENT` | Active again; a new version if its content changed |
| Uploaded again | Active again, whatever the reason: an upload is a person's explicit act |
| `POST /documents/{id}/restore` | Active again, whatever the reason, with the attachments retired as `PARENT` because of it |

- **Retired documents are not searched and are not in releases.** A document's chunks and vectors are active only when their run is the document's active run **and** the document is active. The trigger that maintains `gata_chunks.active` and `gata_chunk_embeddings.active` fires on changes to `active_run_id` and to `status`, and `gata_chunks_fill` applies the same rule to new chunks.
- **Nothing is deleted.** Versions, runs, objects and `active_run_id` stay, so restoring a document makes its last run searchable at once with no reprocessing. Space is reclaimed only by an explicit purge (`DELETE /documents/{id}`), never by a sync.
- **A manual retirement stands.** A sync does not restore a document retired with reason `MANUAL`; it counts the item as skipped.
- A run already in progress when its document is retired completes normally; its chunks are written inactive.

## 6. Safe retirement

A sync retires documents only when both hold:

1. **The listing completed.** Any error while listing fails the sync before anything is retired. An item that was listed but could not be fetched counts as failed and is not retired.
2. **The loss is within the limit.** If the documents to retire exceed both `gata.sources.max-retire-share` (default `0.2`) of the source's active documents and `gata.sources.retire-always-allowed` (default `2`), or the listing is empty while the source has active documents, the sync ends `BLOCKED` with the counts, and retires nothing. New and changed items from the same sync are still ingested. `POST /sources/{id}/sync?allowRetire=all` runs the sync again without the limit. The always-allowed count keeps a deleted file in a small folder from blocking every sync.

The limit exists because the most common causes of a short listing are an expired credential, a renamed folder or space, or a permission change, and none of those should empty a project.

## 7. Sources, credentials and syncs

### `gata_sources`

| Column | Meaning |
|---|---|
| `id`, `project_id`, `type`, `name` | `name` unique (case-insensitive) among the project's live pulled sources; the upload source is named Uploads and left out, so a pulled source of that name never blocks the first upload |
| `config` | JSONB validated by the connector when the source is created or changed |
| `secret_ref` | Name of the environment variable that holds the credential, for example `GATA_SOURCE_CONFLUENCE_TOKEN`. The secret itself is never stored in the database or returned by the API |
| `sync_interval` | ISO-8601 duration, for example `PT1H`; NULL for manual syncs only. Always NULL for `UPLOAD` |
| `next_sync_at` | When the scheduler next starts a sync |
| `cursor` | Change-feed position for connectors that support one |
| `locked_by`, `lease_expires_at` | Lease of the sync in progress |
| `deleted_at` | Soft delete; documents of a deleted source are retired, reason `MANUAL` |

A source is claimed for a sync with `FOR UPDATE SKIP LOCKED` and a lease, the same way the worker claims runs, so several GATA instances can run the scheduler and a source never has two syncs at once. A sync renews its lease while it runs; a sync whose instance stopped is taken over when the lease expires.

### The inbox bucket

`OBJECT_STORE` sources read from one inbox bucket (`gata.sources.inbox.bucket`, default `gata-inbox`), on the same object store connection as GATA's own bucket and never the same bucket. Each project's folder in it is `<customer object name>/<project object name>/`, the names GATA's own bucket uses. A source's optional `config.prefix` is a subfolder of its project's folder (for example `manuals/`), so a project can have several sources; a source can never reach outside its project's folder. `include` and `exclude` are glob lists matched against the key below the source's folder (`*` within a segment, `**` across segments). Folder markers, hidden names and Office lock files are skipped. `GET /sources/{id}` shows the folder to put files in as `location`, for example `s3://gata-inbox/acme-0193abcd/manuals-0193ef01/manuals/`.

Why a separate bucket, and why one bucket rather than one per customer:

- **The inbox holds what customers hand over; GATA's bucket holds what GATA manages.** They need different access: whoever puts files in the inbox, a person or an upload tool, gets write access to the inbox only, and never sees GATA's versions, parse results and exports. A bucket is the boundary an access policy expresses most simply, and a mistake in a prefix condition cannot expose GATA's data.
- **They need different lifecycles.** The inbox can keep object versioning (a deleted or overwritten file can be recovered) and later rules such as deleting files once they are ingested, without touching GATA's storage.
- **GATA's bucket stays GATA's.** A sync lists only the inbox, so it never sees GATA's own objects as items, and GATA's cleanup of objects that belong to nothing never meets a customer's file.
- **One inbox, not one per tenant.** Buckets per account are limited (100 by default on AWS), so a bucket per customer does not scale. A folder per customer and project, with an access policy per folder, gives the isolation an inbox needs.

At startup GATA creates the inbox bucket when `gata.objectstore.create-bucket` is true (development). Otherwise a missing inbox is logged, GATA runs without `OBJECT_STORE` sources, and creating or syncing one reports the missing bucket.

### `gata_source_syncs`

One row per sync: `source_id`, `started_at`, `finished_at`, `status` (`RUNNING`, `DONE`, `BLOCKED`, `FAILED`), `trigger` (`SCHEDULE`, `API`), `allow_retire`, `worker_id`, counts (`listed`, `new_documents`, `new_versions`, `unchanged`, `token_only`, `restored`, `retired`, `retire_blocked`, `skipped`, `unsupported`, `failed`), `error`, and `failures` (JSONB: external id, title and reason per failed item, capped at `gata.sources.max-recorded-failures`, default 500). The status API reads it.

- `skipped`: listed items whose document was retired by hand; left retired.
- `unsupported`: listed items whose extension has no step list; ignored rather than failed, so a folder holding other files does not report failures on every sync.

### The connector contract

```java
package net.peaxy.gata.intake.source;
 
/** One kind of pulled source. Implementations are Spring beans, found by type(). */
public interface SourceConnector {
 
    SourceType type();
 
    /** Checks config when a source is created or changed, and before each sync; throws SourceException.Misconfigured. */
    void validate(SourceConfig config);
 
    /**
     * Every item currently in the source, parents before their children. The stream is consumed
     * once; an exception while it is read fails the sync before anything is retired.
     */
    Stream<SourceRef> list(SourceConfig config);
 
    /** Opens one item's content. Called only for items whose version token changed. */
    SourceContent fetch(SourceConfig config, SourceRef ref);
}
 
/** What a source says an item is, before anything is downloaded. */
public record SourceRef(String externalId, String title, String ext, String versionToken,
                        @Nullable URI link, @Nullable String path, @Nullable String parentExternalId,
                        @Nullable Instant modified) {}
```

The content types are in `net.peaxy.gata.intake.ingestion.model`, because the ingest path reads them and the dependency runs from `source` to `ingestion` only:

```java
/** size -1 when unknown: the content is then spooled to a temporary file, whose length the upload needs. */
public record SourceContent(long size, ContentSupplier content, Map<String, Object> metadata) {}
 
/** Opens the content; may be called more than once (content-type detection, then the upload). */
@FunctionalInterface
public interface ContentSupplier {
    InputStream open() throws IOException;
}
```

The content type is always detected from the bytes with Tika, as for uploads, using `item.<ext>` as the name hint when the title carries no extension (a Jira key, a page title).

`SourceConfig` carries the source's `config` JSON and its resolved secret, with typed accessors (`requiredString`, `strings`, `requiredSecret`) that turn a wrong shape into `Misconfigured`; its `toString` never prints the secret. `SourceException` is sealed: `NotFound`, `ProjectNotFound`, `DocumentNotFound`, `SyncNotFound`, `Misconfigured`, `ListingFailed`, `FetchFailed`, `SyncInProgress`, `InvalidState`, `RunsInProgress`, mapped to ProblemDetail responses by `SourceExceptionHandler`. A blocked retirement is not an exception: the sync ends `BLOCKED`.

### Ingest path

```java
/** Upload and sync both end here; MultipartFile handling stays in IngestionService.upload. */
public UploadResult ingest(ProjectRef project, IngestRequest request)
 
public record IngestRequest(UUID sourceId, String externalId, String title, String ext,
                            @Nullable String versionToken, @Nullable String link, @Nullable String path,
                            @Nullable String parentExternalId, @Nullable Instant modified,
                            Supplier<SourceContent> content, boolean incrementRun, boolean restoreManual) {}
```

1. Check that the extension has a step list (415 otherwise).
2. With a version token, lock the document by `(source_id, external_id)`. A document retired by hand that the request may not restore returns `SKIPPED`; a token equal to the stored one records the source fields, restores a `MISSING` or `PARENT` document, and returns `UNCHANGED`. Neither calls `content`.
3. Otherwise open the content, check its detected type, stream it to staging while hashing, and in one transaction lock or create the document and apply `UploadDecision` exactly as an upload does. Record title, link, path, parent and token on the document; restore it if allowed.

`UploadAction` has two outcomes beyond the upload rules: `UNCHANGED` (token unchanged, content not read) and `SKIPPED` (retired by hand). `UploadResult.restored` says whether the item brought a retired document back.

Upload calls `ingest` with the project's `UPLOAD` source, the lowercased filename as external id, no token, and `restoreManual = true`. Without a token the file is always read, its hash decides, and the hash is stored as the token, so a repeated upload of the same file behaves as it always has.

### Sync

1. Claim the source.
2. Read the listing into memory (external id, token and parent per item; a few hundred bytes each).
3. Ingest each item through `ingest`, wave by wave (parents before children), on virtual threads with `gata.sources.fetch-concurrency` (default 4) in flight. Per-item failures are counted and recorded, and do not stop the sync. If the lease is lost, the remaining items are skipped and the sync fails before retiring anything, because another instance may own the source now.
4. Compute the documents missing from the listing, apply section 6, retire them and their children, and restore listed documents retired as `MISSING` or `PARENT`.
5. Write the sync row, release the lease, set `next_sync_at`.

New versions create runs at step 10, so the worker processes synced files exactly like uploads.

## 8. API

| Method and path | Purpose |
|---|---|
| `GET /projects/{projectId}/sources` | List sources with their last sync |
| `POST /projects/{projectId}/sources` | Create a source (`type`, `name`, `config`, `secretRef`, `syncInterval`); the connector validates `config` |
| `PUT /sources/{id}` | Change name, config, secret reference or interval |
| `DELETE /sources/{id}` | Soft delete; retires the source's documents as `MANUAL` and returns how many. The upload source cannot be deleted |
| `POST /sources/{id}/sync` | 202 with the sync id: start a sync now on this instance; 409 when a sync holds the source. `allowRetire=all` lifts the retirement limit for this sync |
| `GET /sources/{id}/syncs?limit=20` | Recent syncs with counts and failures |
| `GET /syncs/{syncId}` | One sync |
| `POST /documents/{id}/retire` | Retire, reason `MANUAL`, with its attachments as `PARENT` |
| `POST /documents/{id}/restore` | Make active again, with the attachments retired because of it |
| `DELETE /documents/{id}` | Purge: delete the document, its attachments, and their versions, runs and objects; 409 while a worker holds one of their runs |

The upload endpoint is unchanged; an upload answers 200 for `UNCHANGED` and `SKIPPED`, which it does not produce today.

## 9. Release export

Each document in a release carries: document id, source type and name, `external_id`, title, `source_url`, `source_path`, parent document id, version number, SHA-256, `version_token`, `source_modified_at`. Releases are full snapshots of a project's active documents, so retired documents are simply absent; the manifest records `kind: FULL`.

## 10. Schema

One migration, `V1_29__sources.sql`, idempotent with a COMMENT on every table and column:

- `gata_sources` and `gata_source_syncs` as above.
- `gata_documents`: `source_id` (NOT NULL), `external_id` (NOT NULL), `source_url`, `source_path`, `parent_document_id` (self reference, `ON DELETE CASCADE`), `version_token`, `status`, `retired_at`, `retired_reason`. Unique `(source_id, external_id)` replaces the unique index on `(project_id, lower(original_filename))`.
- `gata_document_versions`: `version_token`, `source_modified_at`, `source_metadata`.
- The active-chunk trigger fires on `active_run_id` and `status`, and `gata_chunks_fill` takes `status` into account (section 5).

The migration moves existing documents into an upload source per project (external id = lowercased filename), so it runs on a database with data. A reset and re-ingest is not required.

## 11. Configuration

`gata.sources.*` in `application.yaml`: `scheduler-enabled`, `poll-interval` (30s), `lease-duration` (5m), `heartbeat-interval` (1m, at most half the lease), `max-concurrent-syncs` (2), `fetch-concurrency` (4), `max-retire-share` (0.2), `retire-always-allowed` (2), `max-recorded-failures` (500), and `inbox.bucket` from `SOURCES_INBOX_BUCKET` (default `gata-inbox`; must differ from `gata.objectstore.bucket`). `SourceConfig` carries the project with its object names, so a connector can place the project in shared storage.

## 12. Code

| Package | Contents |
|---|---|
| `ingestion.model` | `IngestRequest`, `SourceContent`, `ContentSupplier`, `DocumentStatus`, `RetireReason`; `UploadAction` and `UploadResult` with the source outcomes |
| `ingestion` | `IngestionService.ingest` (the shared path) and `upload`; `IngestionRepository` with the source columns |
| `source` | `SourceConnector`, `SourceRef`, `SourceConfig`, `SourceConnectors`, `Globs`; `SourceService` (CRUD, validation, secrets); `SyncService` (runs a sync, holds the lease); `SyncPlan` (retirements, limit, ingest order; no I/O); `SourceScheduler`; `DocumentLifecycleService`; `SourceRepository`, `DocumentLifecycleRepository`; `SourceController`, `SourceExceptionHandler` |
| `source.objectstore` | `ObjectStoreConnector`; `InboxStore`, the inbox bucket as its own type, so every existing injection of `ObjectStoreService` still means GATA's bucket; `InboxStoreConfig` |
| `objectstore` | `ObjectStoreProperties.withBucket`: the same connection for the inbox |

Unit tests: `SyncPlanTest`, `SourceConfigTest`, `GlobsTest`, `ObjectStoreConnectorTest`.

## 13. Done when

- An upload behaves as before: the same file uploaded twice reports `EXISTING`, a changed file creates a new version.
- An `OBJECT_STORE` source synced three times shows: new files created, a changed file as a new version, an untouched file as `unchanged` without being read, a deleted file retired, and the deleted file restored without reprocessing when it is put back.
- A sync whose folder was emptied or whose prefix points at the wrong folder ends `BLOCKED` and retires nothing; `allowRetire=all` retires as expected.
- A retired document's chunks and vectors are inactive, it is absent from search results, and restoring it makes them active again.
- A manually retired document stays retired through later syncs.
- Two GATA instances running the scheduler never sync the same source at the same time.
 