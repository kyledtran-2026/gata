# GATA-Intake API notes for the UI

Two parts: how the API works (request formats and behavior), then what to change in the prototype.

Request formats and behavior that the OpenAPI document does not show correctly or at all. Taken from the controllers and services in the GATA-Intake project; not tested against a running server. Where this file and `/v3/api-docs/admin` disagree, use this file.

All paths are under `/api/v1`. Send the key as `X-API-Key`. Errors are RFC 9457 problem details: show `detail`, which names the field at fault.

## Why the OpenAPI document is wrong in places

Several Java records share a simple name, and springdoc names schemas by simple name unless `springdoc.use-fqn` is on, so one record's schema can stand in for another's. Do not trust these schema names:

| Schema name | Used by |
|---|---|
| `UpdateRequest` | ingestion settings, question settings, API keys |
| `SettingsResponse` | ingestion settings, question settings |
| `CreateRequest`, `CreatedKey` | API keys, sync keys |
| `Summary` | release feedback, pipeline status, failed model calls |
| `ProfileSummary`, `ProfileDetail`, `SaveResult`, `ValidationResult` | extraction profiles, question profiles |

## Customers

`POST /customers` (201), **platform key only**. `PUT` and `DELETE /customers/{customerId}` are platform only too; a customer key gets 403.

```json
{ "name": "Peterbilt Trucks", "description": "Truck service manuals", "metadata": {} }
```

- `name`: required, at most 200 characters; 409 when an active customer already has it. `description`: at most 2000.
- There is no contact field. Leave it out, or keep it in `metadata`, a free-form object.
- PUT takes the same fields, all optional; a missing field is left as it is, and `metadata`, when given, replaces the whole object. Projects work the same way.
- DELETE also deletes the customer's projects and revokes all their API keys and sync keys. Deleting a project revokes its project keys and sync keys. Say so in the confirmation.

## Enabling and disabling customers and projects

| Call | Key needed |
|---|---|
| `POST /customers/{customerId}/disable`, `…/enable` | Platform key |
| `POST /projects/{projectId}/disable`, `…/enable` | Customer WRITE key or platform key |

- `disable` takes an optional body `{ "note": "Contract ended" }`, at most 2000 characters. All four answer 200 with the customer or project. Repeating one changes nothing: the first time and note stay.
- Customers and projects carry `state`, `disabledAt` and `disabledNote`. `state` is `ENABLED`, `DISABLED`, or for a project `CUSTOMER_DISABLED` (enabled itself, but its customer is not). Labels: `GET /enums/tenantState`.
- **Its API keys and sync keys stop working (401)** and work again after enabling. Disabling a project stops only that project's keys. The key list shows them with state `DISABLED`.
- **A disabled project can be read but not changed**: every change is a 409 whose `detail` names what is disabled. Turn off the buttons for uploads, settings, sources, refreshes, releases and new keys. Still allowed: enable, delete, revoke a key, retire a release.
- Enabling a customer does not enable a project that was disabled on its own.
- **History:** `GET /customers/{customerId}/events?limit=100` lists when the customer and its projects were disabled, enabled and deleted, newest first (limit at most 1000; platform key or customer key). With a platform key, `GET /customers/events` lists every customer's, and `?customerId=` also finds a deleted customer's. One event: `{ id, event, customerId, customer, projectId, project, actor, remoteAddr, note, created }`; `projectId` is null when it is about the customer itself. Labels: `GET /enums/tenantEvent`.
- **Ingestion pauses.** A step already running finishes; then the run's state is `DISABLED` in `GET /pipeline/runs`, and it goes on from there after enabling. `GET /pipeline/summary` counts such runs in `states.DISABLED` and per step in `disabled`. Held runs stay `HELD`. Scheduled syncs wait too.

## Profiles

Extraction and question profiles work the same way. `{kind}` is `extraction-profiles` or `question-profiles`.

| Call | Does |
|---|---|
| `GET /{kind}` | Built-in profiles |
| `GET /customers/{customerId}/{kind}` | Built-in and the customer's own, newest version of each |
| `GET /{kind}/{profileId}/source` | The YAML as stored, comments included |
| `POST /{kind}/validate` | Checks YAML without saving: always 200 with `{ valid, problems, name, ... }` |
| `POST /customers/{customerId}/{kind}` | Saves YAML (`Content-Type: application/yaml`). 201 for a new version, 200 when the same YAML is already stored. Needs a customer WRITE key or a platform key |

- **To clone a profile:** read its `/source`, change `name`, and POST it. There is no clone call.
- **The YAML is the whole profile.** `name` and `description` are read from it; there are no separate fields.
- **`name` must match `[a-z0-9][a-z0-9._-]{0,63}`**: lowercase, no spaces. `Contract copy` is refused; `contract-copy` works.
- **An unknown key is an error.** There is no `version` key: the server numbers the versions.
- Saving under an existing name adds a version. Saving under a new name creates another profile, so a profile cannot be renamed.
- A project keeps the version it selected until someone selects a newer one.
- An invalid profile is a 400 whose `detail` is general. **The reasons are in `problems`**, a list of texts: show all of them.

Extraction profile: top-level keys `name`, `description`, `structure`, `tables`, `chunking`, `questions`. Start new ones from a clone; the heading rules are regular expressions and hard to write from nothing.

Question profile: describes who asks, not the output. Only these keys:

```yaml
name: fleet-technician
description: Technicians who service Peterbilt trucks
audience: >
  Technicians who use service manuals in the workshop. They ask for torque values,
  part numbers, procedures and fault codes, in short, direct questions.
examples:
  - What torque is applied to the rear axle drain plug?
```

- `audience`: required, at most 1500 characters. `description`: at most 500.
- `examples`: optional, at most 5, each at most 300 characters, no repeats.
- How many questions are written is not in the profile: it is in `PUT /projects/{projectId}/question-settings` (`perChunk`, `perKind`, `kinds`, `minTokens`).
- To try a draft before saving: take a chunk id from `GET /projects/{projectId}/question-preview/sample`, then POST the YAML to `/chunks/{chunkId}/question-preview`. It waits for the model, so allow minutes.
- Select one for a project with `PUT /projects/{projectId}/question-profile` and `{ "profileId": "..." }`; DELETE returns to the default.

## Sources

`POST /projects/{projectId}/sources` (201) and `PUT /sources/{sourceId}` (200) take the same body and return the source.

```json
{
  "type": "OBJECT_STORE",
  "name": "Peterbilt service manuals",
  "config": { "prefix": "manuals/", "include": ["**.pdf"], "exclude": ["drafts/**"] },
  "secretRef": null,
  "syncInterval": "PT24H"
}
```

- `name`: required, at most 200 characters, unique in the project (a duplicate is refused).
- `type`: required on POST. On PUT it may be left out, and cannot change.
- **PUT replaces every field.** Read the source first and send back `config` and `secretRef` unchanged if the form does not edit them.
- `config` for `OBJECT_STORE`, all optional: `prefix` (a folder below the project's inbox folder, no `..`), `include` and `exclude` (lists of globs; `*` within a folder, `**` across folders).
- `secretRef`: the *name* of an environment variable on the server, never the credential. `OBJECT_STORE` does not need one.
- `syncInterval`: ISO-8601 duration of at least `PT1M`; null means manual only. **It comes back normalized**: `P1D` is returned as `PT24H` and `P7D` as `PT168H`. Compare durations, not strings.
- `location` in the response is the folder to put files in. Show it after saving.
- `UPLOAD` cannot be created, changed or deleted; the first upload to a project creates it.
- `CONFLUENCE`, `GDRIVE` and `JIRA` are defined types without a connector. Offer only `OBJECT_STORE` in the form.

## Ingestion settings

`PUT /projects/{projectId}/ingestion-settings`

```json
{ "holdAfterStep": "parse_mineru", "candidateProfileIds": ["<extraction profile id>"] }
```

- **PUT replaces both fields.** Null or missing `holdAfterStep` removes the hold; null, missing or `[]` removes the candidates. To change one, read the settings and send both.
- `holdAfterStep`: a step code or id, any step after `upload` and before `completed`. Use `parse_mineru` (200) or `parse_authored` (210) to stop after parsing.
- `candidateProfileIds`: at most 10. None: the best of all visible profiles. One: always that profile. Several: the best of them.
- To add or remove a project profile, send the whole new list. To go back to the default, send both fields as null; there is no DELETE.
- A changed hold affects new runs only.

Response of GET and PUT:

```json
{
  "projectId": "...",
  "holdAfterStep": 200,
  "holdAfterStepCode": "parse_mineru",
  "profileSelection": "PINNED",
  "candidateProfiles": [{ "id": "...", "name": "mil-std" }]
}
```

`profileSelection` is `ANY_VISIBLE`, `PINNED` or `BEST_OF_CANDIDATES`. Each candidate is a full profile summary; two fields are shown here.

`POST /projects/{projectId}/ingestion/release?clearHold=true` lets all held runs continue and removes the hold. `POST /runs/{runId}/release` does it for one run.

## Rerunning documents

Four different operations. The UI should name them separately.

| Goal | Call | Allowed when |
|---|---|---|
| Continue a failed run from the step that failed | `POST /runs/{runId}/retrigger` | Run is FAILED, else 409 |
| Redo a finished run from a step | `POST /runs/{runId}/refresh?fromStep=&mode=` | Run is completed or FAILED, else 409 |
| The same for every document of a project | `POST /projects/{projectId}/refresh?fromStep=&mode=&onlyGaps=` | `fromStep` is required here |
| Start over from parsing, as a new run | `POST /projects/{projectId}/documents?incrementRun=true` with the file | No unfinished run, else 409 `IN_PROGRESS` |

- `fromStep`: a step code or id, `check_language` or later. Default for one run: `describe_images`. A run that failed with `Document is fr, project is en` is refreshed from `check_language` after the project's language is corrected; a retrigger keeps the old language and fails again. **That step and every later one run again.** A step the document type does not have is a 400.
- `mode`: `STALE` (default) redoes results written by another model or prompt version. `ALL` redoes every result. `FAILED` redoes only failed and missing results. Failed and missing results are redone in every mode. Labels: `GET /enums/refreshMode`.
- All answer 202 (a new run: 201) and work in the background. During a refresh the document's existing data stays searchable.
- A project refresh returns `{ requested, skipped, ... }`. Each skipped document has a `reason`: show the list.
- **Starting over needs the file again**, under the same file name. There is no call that starts over from the file GATA has stored. The upload call reaches only documents that were uploaded: for a document from a synced source it would create a second document.
- Uploading an unchanged file without `incrementRun=true` starts nothing when its last run is completed. The answer says so: `action` is `EXISTING`.

## Completed with gaps

A run with state `COMPLETED_WITH_GAPS` finished and is searchable, but at least one step did not do all its work.

**Which steps:** `gapSteps` in `GET /pipeline/runs` and `GET /pipeline/runs/{runId}`, a list of step ids. `GET /pipeline/runs?state=COMPLETED_WITH_GAPS` lists only such runs.

**How much:** `steps[].result` in `GET /pipeline/runs/{runId}`, one per step:

```json
{
  "step": 600, "stepCode": "questions", "status": "PARTIAL",
  "itemsTotal": 520, "itemsOk": 470, "itemsFailed": 30, "itemsSkipped": 20,
  "coverage": 0.94, "error": "...", "updated": "..."
}
```

- **The percentage is `coverage` × 100, per step.** It is `itemsOk / (itemsTotal - itemsSkipped)`: here 470 of 500, 94%. Skipped items were left out on purpose and are not a gap.
- `status`: `DONE`, `PARTIAL` (some items failed), `SKIPPED` (the step could not process this document), `FAILED`. PARTIAL and SKIPPED are gaps.
- `coverage` and the counts are null for a step without items and for a SKIPPED step: show the status and `error` instead.
- **There is no percentage for the whole run**, because steps count different things (images, tables, chunks). Do not average them. `percent` of a run is the progress of its current step, not this.
- The run list has `gapSteps` but no coverage; read the run's details for it.

**What failed:** `GET /runs/{runId}/llm-failures?step=questions` lists the failed model calls: item label, page, kind (`TRUNCATED`, `INVALID_JSON`, `NO_USABLE_ANSWER`, `REJECTED`, `TIMED_OUT`), error and model. An item can have two entries, its first call and the retry.

**Fill the gaps:**

- One run: `POST /runs/{runId}/refresh?fromStep=<first of gapSteps>&mode=FAILED`
- A project, one step at a time: `POST /projects/{projectId}/refresh?fromStep=questions&mode=FAILED&onlyGaps=true`

**Across a project:** `GET /metrics/coverage?projectId=` gives average coverage and the number of runs below 100% per step. `GET /metrics/overview?projectId=` has `runs.completedWithGaps`. Both default to the last 7 days.

## API keys

`POST /customers/{customerId}/api-keys` (201). Needs a platform key or a customer WRITE key.

```json
{
  "title": "Peterbilt upload tool",
  "ownerContact": "ops@example.com",
  "scope": "PROJECT",
  "projectId": "...",
  "level": "WRITE",
  "description": null,
  "expiresAt": "2027-06-30T00:00:00Z",
  "allowedCidrs": [],
  "replacesKeyId": null
}
```

- Required: `title` (at most 200, unique for the customer), `ownerContact` (at most 320), `scope` (`CUSTOMER` or `PROJECT`), `level` (`READ` or `WRITE`).
- `projectId`: required for `PROJECT`, must be left out for `CUSTOMER`.
- `expiresAt`: optional; the server sets a default. It cannot be later than the creating key's own expiry.
- `allowedCidrs`: empty means any address; at most 32.
- Response: `{ "key": "gak_...", "apiKey": { ... } }`. **`key` is returned only this once**, so the page must show it with a copy button.

`PUT /customers/{customerId}/api-keys/{keyId}` takes only `title`, `description`, `ownerContact`, `allowedCidrs`. A null or missing field is left as it is. Scope, level, project and expiry never change: create a new key with `replacesKeyId`, then revoke the old one.

`POST /customers/{customerId}/api-keys/{keyId}/revoke` takes `{ "reason": "NOT_NEEDED", "note": null }`. Reasons: `COMPROMISED`, `ROTATED`, `NOT_NEEDED`. `GET /enums/revokeReason` also lists `OWNER_DELETED`, which only a delete sets: leave it out of the form.

`GET /customers/{customerId}/api-keys/{keyId}/events?limit=100` returns the key's history, newest first: changes and refused attempts.

## Sync keys

Create, list and revoke only. To rename or replace one, create a new key and revoke the old one; a project has at most two active keys. POST takes `{ "label": "..." }` and returns `{ id, label, prefix, created, key }`, with `key` shown only once.

## Questions

Questions are search questions the model wrote for each chunk. **They have no stored answers**: show the document, section and pages each one came from. They belong to a document's run, not to a release.

These endpoints are written; check that the server's build has them (they are in its `/v3/api-docs/admin` if so).

| Call | Returns |
|---|---|
| `GET /documents/{documentId}/questions?limit=500&after=` | `{ documentId, projectId, runId, activeRun, questions, next }`; pass `next` as `after`, null on the last page |
| `GET /documents/{documentId}/questions/summary` | counts per kind, question number and model |
| `GET /projects/{projectId}/questions/sample?n=50&seed=42` | `{ projectId, seed, n, returned, questions }`; the same seed gives the same sample |

One question: `{ chunkId, documentId, fileName, ordinal, kind, sectionPath, pageLabels, questionNo, question, model, promptVersion }`.

## Evaluation set

- Save: `PUT /projects/{projectId}/evaluation-set`, body YAML or JSON. Returns `{ "questions": 25 }`.
- Generate a draft: `GET /projects/{projectId}/questions/sample?format=evaluation` returns a set in YAML that can be saved with the PUT (same availability check as above).
- Reading the stored set back: no operation.

## Feedback

`GET /releases/{releaseId}/feedback/summary`

```json
{
  "releaseId": "...", "records": 120, "rated": 80, "meanRating": 4.1,
  "ratings": { "3": 10, "4": 42, "5": 28 },
  "notRelevant": [{ "documentId": "...", "documentVersion": 1, "ordinal": 57, "times": 4 }]
}
```

A list of single feedback records: no operation.

## Steps, states and labels

Do not keep a list of steps or labels in the UI. `GET /enums` returns every coded value with its label and description; `GET /enums/step` returns the steps. A PDF may also have `reread_text` (205), and every parsed document `check_language` (215), depending on the server's build. The steps are `upload`, `parse_mineru`, `parse_authored`, `describe_images`, `reread_table_pages`, `extract_tables`, `chunk`, `context_lines`, `questions`, `embed`, `completed`.

## Operations that do not exist

| Wanted | What to do in the UI |
|---|---|
| Pause a running run | Leave it out. A hold is a project setting that new runs copy; a held run can be released |
| Delete a profile | Leave it out. A save creates a new version |
| Edit a sync key | Create a new one and revoke the old one |
| Read the stored evaluation set | Keep disabled |
| List feedback records | Show the summary |
| Start over from the stored file | Ask for the file again; not possible for a document from a synced source |

---

# Changes to make in the prototype

From running the prototype with its mock data, every screen, on 2026-12-23. Its real API mode has not been tested.

## Missing or incomplete

| Feature | State in the prototype | Needed |
|---|---|---|
| Create a customer | **Missing.** Customers can only be chosen from a list | A Customers page or a "New customer" action, shown only with a platform key |
| Create an extraction profile from a clone | Only as **Duplicate** in a row of the Extraction profiles page. "New extraction profile" starts from an almost empty text, and project settings offer no way to create one | A "Start from" choice in the New form (built-in profiles, the customer's own, or empty), also reachable from project settings |
| Create a question profile | Exists, with **Duplicate** in each row, but **the API refuses a profile made from its starting text** (see below) | A form with fields for name, description, audience and up to 5 examples, and the same "Start from" choice |
| Rerun a document | **Partly.** One **Refresh** action per run, without choices. It calls retrigger for a failed run and refresh with the defaults otherwise | See "Rerun" below |
| Details of a run with gaps | **Missing.** Such a run shows as Completed, and the details show no counts, percentage or errors per step | See "Runs with gaps" below |
| Manage keys | Exists: API keys (add, edit, delete) and sync keys (add, delete). Saving API keys is switched off in API mode; the formats are above | Expiry date, description, allowed addresses, a reason when revoking, a "Replace" action that sets `replacesKeyId`, and the key's history |

Also without a screen: releasing all held runs of a project, question settings, search, and pipeline and service status.

## Rerun

1. Name the action by what it does: **Retry** for a failed run, **Refresh** for a completed one.
2. Refresh opens a dialog with the step to start from (from `GET /enums/step`, `check_language` or later) and the mode.
3. Add **Refresh all documents** to the project, with the same choices and "Only documents with gaps". Show the skipped documents and their reasons.
4. Add **Start over** on uploaded documents: it asks for the file again and sends `incrementRun=true`.
5. After an upload, read `action` in the answer. The page says "1 document uploaded" and opens Runs even when nothing was started.

## Runs with gaps

1. Give `COMPLETED_WITH_GAPS` its own status and filter, "Completed with gaps", and count it on the project and Home pages.
2. In the run list, name the steps from `gapSteps`.
3. In the run's details, show each step's status, "470 of 500 (94%)" and `error`. For a gap, link to the failed items.
4. Add **Fill gaps** to the run and to the project.
5. Include such runs in the mock data; it has none.

## Profile form

Both kinds of profile use one form. Found by comparing its code with the API's YAML checks; items 1 and 2 make the API refuse the profile:

1. The starting text contains `version: 1`, an unknown key. Remove it. For a question profile it also lacks the required `audience`.
2. Names with capitals or spaces are accepted, and Duplicate proposes `<name> copy`. Check the name against the pattern and propose `<name>-copy`.
3. The Description field is not written into the YAML, so it is lost. Write it as `description:`.
4. The example YAML in the mock data uses keys that do not exist (`per-chunk`, `language`, `ocr`, `headings`). Use the built-in files' format.
5. Changing the name in Edit creates a second profile. Make the name read-only in Edit.
6. Only `detail` is shown on an error. Show `problems`.

## Texts and controls that do not match the API

| Where | Now | Correct |
|---|---|---|
| Delete a source | "Documents that are already in the project stay" | **The source's documents are retired** |
| Publish dialog, Questions and answers tab | Questions and answers are generated on publish | Questions are written during ingestion (step 600), without answers. Do not hide the tab until a release exists |
| Question profile | "The next release uses this profile" | Runs that reach step 600 after the change use it |
| Ingestion setting | One profile; hold *before* a step | Up to 10 candidates; hold *after* a step |
| Feedback | Helpful / Not helpful | A numeric rating, summarized per release |
| Upload | PDF and DOCX, 200 MB | pdf, doc, docx, ppt, pptx, rtf, odt, odp, epub, html, htm, png, jpg, jpeg, md, markdown, txt, csv, tsv, xlsx, xls; up to 500 MB |
| New source | Offers Confluence, Google Drive and Jira; asks for a bucket | Only Object store; ask for a folder and file patterns |
| New API key | The contact "gets a message before the key expires" | No such message is known. Remove the text, and add an expiry date |
| API key prefixes (mock) | `gck_`, and `gpk_` for project keys | `gak_` for both; `gpk_` marks platform keys |
| System information | PLI library versions | `GET /version` |

## Layout and safety

- **Publish defaults to Production.** Default to QA, or require a choice.
- **Runs:** at 1440 px the Error column is out of view. Move it next to Status.
- **API keys:** at 1440 px the Expires column is out of view. Move it next to Status.
- **Phone width:** the project page's buttons cover its name, and the page scrolls sideways.

## Speed

Home reads up to 2,000 runs per project to count them, and repeats that every 3 seconds while a run is active. Instead:

- `GET /metrics/tenants?from=<30 days ago>` for documents, completed and failed runs of every project in one call. Refresh it about once a minute, not every few seconds. The default period is 7 days.
- `GET /metrics/throughput?projectId=&bucket=DAY` for runs per day.
- `GET /pipeline/summary?projectId=` for running, queued and held counts. This one may be polled every few seconds.
