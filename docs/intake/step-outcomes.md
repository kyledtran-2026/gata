# Step outcomes and model failure records

A run finishes when every **required** step finishes. Model steps that only enrich a document are **optional**: a problem with one of their items is recorded and the run goes on, and a step that cannot do its work on this document is recorded as skipped and the run goes on. Every step reports what it produced (status and coverage), and every failed model call is stored with the exact request, so anyone can reproduce it against the same or another model.

Server problems are not data problems. A model server that is down, refuses work, or times out on several items in a row stops the step with Retry, required or optional, and the run fails after `gata.worker.max-attempts` as any other step does.

## 1. Required and optional steps

Whether a step is optional depends on the document type: an image description enriches a PDF figure, but for an uploaded image it is the content. So the setting is per type, next to the step list.

| Types | Steps | Optional |
|---|---|---|
| pdf, doc, docx, ppt, pptx, odt, odp, rtf, epub, html | 10, 20, 25, 26, 27, 30, 50, 60, 70, 100 | 25, 26, 27, 50, 60 |
| md, markdown, csv, tsv, xlsx, xls | 10, 21, 27, 30, 50, 60, 70, 100 | 27, 50, 60 |
| txt | 10, 21, 30, 50, 60, 70, 100 | 50, 60 |
| png, jpg, jpeg | 10, 25, 30, 60, 70, 100 | 60 |

Parsing (20, 21), chunking (30) and embedding (70) are always required: without them there is nothing to search. A type's actual step list is what `gata_map_ingestion_steps.steps` says; the optional column only marks which of its steps may be skipped.

- `gata_map_ingestion_steps.optional_steps INTEGER[]`: a subset of `steps`, never containing 10 or 100 (checked).
- `gata_ingestion_runs.optional_steps INTEGER[]`: copied with `steps` when the run is created and when a refresh copies the current step list, so changing a type does not change runs already under way.

## 2. What a step result means to the worker

Step handlers return the same `StepResult` as now. `Done` carries the step's item counts (section 3). The worker decides what each result means from the result and from whether the step is optional:

| Handler returns | Required step | Optional step |
|---|---|---|
| `Done`, no failed items | step DONE, run moves on | step DONE, run moves on |
| `Done`, some failed items | step PARTIAL, run moves on | step PARTIAL, run moves on |
| `Retry` (server problem) | retried; after the last attempt the run is FAILED | the same: retried, then the run is FAILED |
| `Fail` (this document cannot be processed by the step) | the run is FAILED | step SKIPPED, run moves on |

`Retry` always means the server or the environment: model server down, 429/5xx, too many timeouts in a row, object store errors. `Fail` always means this document: a content list that cannot be read, a profile that does not apply. The split already holds in the step handlers; the worker now acts on it.

A SKIPPED step leaves the run's `step_status` DONE, so the claim query moves the run to the next step unchanged. The skip is recorded in the step results (section 3) and the attempt is closed with the outcome `SKIPPED` in `gata_ingestion_step_log`.

Later steps work with whatever an optional step left: chunking without image or table descriptions, embedding without questions. Each step treats a missing result the way it already treats a FAILED item.

### Run completion

A run is **complete** at step 100, as now: `completed_at` is set and the run becomes the document's active run (unless the document already points to a run of a newer version). A complete run whose results include a PARTIAL or SKIPPED step is complete **with gaps**. It is searchable at once, and a refresh fills the gaps later (section 6).

`gata_run_status.state` gains `COMPLETED_WITH_GAPS` next to `COMPLETED`.

## 3. Step results

One row per run and step: where the run stands, not how it got there. Attempts stay in `gata_ingestion_step_log`; step-specific numbers stay in the attempt's `details`.

```sql
gata_run_step_results (
    ingestion_run_id UUID    NOT NULL REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    step             INTEGER NOT NULL REFERENCES gata_ingestion_steps (id),
    status           VARCHAR(10) NOT NULL,      -- DONE, PARTIAL, SKIPPED, FAILED
    items_total      INTEGER,                   -- NULL for steps without items (20, 21, 30, 100)
    items_ok         INTEGER,
    items_failed     INTEGER,
    items_skipped    INTEGER,                   -- left out on purpose: too short, too small, kind not selected
    coverage         NUMERIC(5, 4),             -- items_ok / (items_total - items_skipped); NULL without items
    error            TEXT,                      -- reason of a SKIPPED or FAILED step; first item error of a PARTIAL one
    updated          TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (ingestion_run_id, step)
)
```

- **Coverage** counts only items the step meant to process. A chunk below `minTokens` gets no questions by design; that is `items_skipped`, not a gap. A step with nothing to do (no images in a document) has `coverage` 1.
- **Counts are the run's, not the attempt's.** A question set reused from an earlier run or kept from an earlier attempt counts as OK. Step 60 already knows these totals (`QuestionRepository.totals`); every model step reports the same four numbers.
- **Written by the worker** when it closes an attempt (`DONE`, `PARTIAL`, `SKIPPED`, `FAILED`), in the same transaction as the run update. A refresh or retrigger from a step deletes the results of that step and every later one, so the table never shows results of work that is being redone.

`StepResult.Done` gains `@Nullable ItemCounts items`, a record of the four counts. Steps without items pass null.

## 4. Model failure records

Every model call that fails for an item is stored with what is needed to send it again: the item, the exact request body, and what came back.

```sql
gata_llm_failures (
    id               UUID PRIMARY KEY DEFAULT uuidv7(),
    ingestion_run_id UUID    NOT NULL REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    step             INTEGER NOT NULL REFERENCES gata_ingestion_steps (id),
    item_type        VARCHAR(20) NOT NULL,      -- CHUNK, IMAGE, TABLE, TABLE_PAGE
    item_key         TEXT    NOT NULL,          -- stable id of the item within the run (see below)
    item_label       TEXT    NOT NULL,          -- for people: chunk 42 "3.2 Hydraulic reservoir" ("Remove the four…")
    chunk_id         UUID,                      -- set for CHUNK items, so the chunk can be joined
    element_index    INTEGER,                   -- set for content-list items (IMAGE, TABLE)
    page_idx         INTEGER,                   -- 0-based page, when the item has one
    call_no          INTEGER NOT NULL,          -- 1 for the first call, 2 for the retry with another seed
    kind             VARCHAR(20) NOT NULL,      -- TRUNCATED, INVALID_JSON, NO_USABLE_ANSWER, REJECTED, TIMED_OUT
    error            TEXT    NOT NULL,
    model            VARCHAR(200) NOT NULL,
    prompt_version   VARCHAR(64)  NOT NULL,
    request          JSONB   NOT NULL,          -- the /chat/completions body as sent, images replaced (below)
    images           JSONB   NOT NULL DEFAULT '{}'::jsonb,  -- placeholder -> object key
    response         JSONB,                     -- NULL when nothing came back (timeout)
    duration_ms      BIGINT  NOT NULL,
    created          TIMESTAMPTZ NOT NULL DEFAULT now()
)
```

Indexes: `(ingestion_run_id, step)`, `(chunk_id)`, `(step, kind, model)` for cross-project analysis.

### What is stored

- **One row per failed call.** A cut-off call and its retry with another seed are two rows (`call_no` 1 and 2): the two calls failed differently, and comparing models needs both.
- **The request as sent.** `LlmService` builds the body, sends it, and attaches it to the result: `LlmException` and `Completion` both carry an `LlmCall` (request body, response summary, duration). So a failure found after a successful call ("no usable question") is recorded as faithfully as one the server caused. The seed and temperature of a retry are in the body.
- **The response, whole.** `finish_reason`, `usage`, the full `content` and the full `reasoning_content`. Both are bounded by the call's `max_tokens`, so a runaway generation is at most a few tens of kilobytes, and its whole text is what shows the loop.
- **Images by reference.** A vision request carries images as base64 data URLs of up to `max-image-size` (20 MB); base64 does not compress. The stored request has a placeholder in place of each image, `gata-image:sha256:<hex>`, and `images` maps each placeholder to the object key the step read it from. The API puts the images back (section 5).
- **Item keys** are stable across attempts and refreshes of the run: the chunk id for CHUNK, `element:<index>` for IMAGE and TABLE, `table:<id>:page:<idx>` for TABLE_PAGE.

### Lifetime

Rows are the run's: deleted with the run (cascade), and deleted for an item when the item later succeeds, so the table holds what is **still** failed, as the item tables do. The step that stores a successful item result deletes that item's failure rows in the same transaction.

`LlmFailureRecorder` (intake) is the one way in: `record(runId, step, ItemRef, LlmCall, kind, error)` and `clear(runId, step, itemKey)`. `ItemRef` is a record of the item columns, built by each step (`QuestionStepHandler.label` makes the CHUNK label).

### What is not stored

Calls that never reached a model (a missing image file) have no request; they stay as the item's FAILED row only. Server problems that stop the step (section 2) are attempts, not item failures, and stay in the step log; the chunk they were on is named in the attempt's error.

## 5. Failure API

All under `/api/v1`, read-only, with the access rule of the run or project. The request contains the document's text, so it is exactly as visible as the document's chunks.

| Endpoint | Access | Returns |
|---|---|---|
| `GET /runs/{runId}/llm-failures?step=&kind=` | `@Access(RUN, runId, READ)` | List: id, step, item type, label, chunk id, call no, kind, error, model, created |
| `GET /runs/{runId}/llm-failures/{failureId}` | `@Access(RUN, runId, READ)` | The full record, request and response included, images as placeholders |
| `GET /runs/{runId}/llm-failures/{failureId}/request?model=&inlineImages=true` | `@Access(RUN, runId, READ)` | Only the request body, ready to POST to any OpenAI-compatible `/v1/chat/completions` |
| `GET /projects/{projectId}/llm-failures?step=&kind=&model=&limit=&before=` | `@Access(PROJECT, projectId, READ)` | The list for every active run of the project, newest first, paged by `before` |

- `model` replaces only the `model` field. Prompt, schema and sampling stay as sent, so a run against another model is a fair comparison.
- `inlineImages=true` (the default) reads each referenced object and writes the data URL back into the body. An object no longer in the store is a 409 naming its key.
- A failure id that is not of the run in the path is 404, so a run key cannot read another run's failures by guessing ids.

`scripts/replay-llm-failures.ps1` takes a project or run, a target server and an optional model, sends each failed request there, and prints per failure the original kind and what the target returned (`finish_reason`, tokens, time, whether the content parses against the request's schema). It is how a model is evaluated on the failures before it is switched to.

## 6. Status, metrics and gap filling

- **Run status** (`GET /runs/{runId}`) adds `completeness` (`COMPLETE`, `COMPLETE_WITH_GAPS`, or null before step 100) and `steps`: every result row with its counts, coverage and error.
- **Pipeline status** counts `COMPLETED_WITH_GAPS` runs apart from `COMPLETED`.
- **Metrics** add coverage per step (average and the share of runs below 1) and model failures grouped by step, kind and model, from `gata_llm_failures`.
- **Filling gaps.** `POST /projects/{projectId}/refresh?fromStep=&mode=FAILED&onlyGaps=true` refreshes only the active runs whose result for `fromStep` is PARTIAL or SKIPPED. Mode FAILED redoes only failed and missing items, so a refresh of a run with three failed chunks makes three model calls, then re-embeds what changed.

## 7. Errors people read

Every error that is about an item names it, in the step log, the run's `error`, logs and failure records alike: the item label, and the id that finds it (chunk id, element index and page, table id). Times are written with `Durations` (`claude/wait-times/`): the time of the failing call, and for retried calls the number of tries and the total.
