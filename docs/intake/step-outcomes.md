# Step outcomes and model failure records

A run finishes when every **required** step finishes. Model steps that only enrich a document are **optional**: a problem with one of their items is recorded and the run goes on, and a step that cannot do its work on this document is recorded as skipped and the run goes on. Every step reports what it produced (status and coverage), and every failed model call is stored with the exact request, so anyone can reproduce it against the same or another model.

Server problems are not data problems. A service that does not answer (MinerU, a model server, the embedding server) stops the step with Paused: the service is paused, no step that needs it runs until a probe finds it back, and the run waits without using attempts (`claude/llm-lane-plan.md`, stage 3). A server that answers but times out on several items in a row stops the step with Retry, required or optional, and the run fails after `gata.worker.max-attempts` as any other step does.

## 1. Required and optional steps

Whether a step is optional depends on the document type: an image description enriches a PDF figure, but for an uploaded image it is the content. So the setting is per type, next to the step list.

| Types | Steps | Optional |
|---|---|---|
| pdf | 100, 200, 205, 215, 300, 310, 320, 400, 500, 600, 700, 1000 | 205, 300, 310, 320, 500, 600 |
| doc, docx, ppt, pptx, odt, odp, rtf, epub, html, htm | 100, 200, 215, 300, 310, 320, 400, 500, 600, 700, 1000 | 300, 310, 320, 500, 600 |
| md, markdown, csv, tsv, xlsx, xls | 100, 210, 215, 320, 400, 500, 600, 700, 1000 | 320, 500, 600 |
| txt | 100, 210, 215, 400, 500, 600, 700, 1000 | 500, 600 |
| png, jpg, jpeg | 100, 300, 400, 600, 700, 1000 | 600 |

Parsing (200, 210), chunking (400) and embedding (700) are always required: without them there is nothing to search. The language check (215) is required so that it can stop a document that is in the wrong project before the optional model steps work on it. Step `reread_text` (205) reads a PDF's text layer again with PDFBox; when it cannot (a PDF PDFBox cannot open), the run goes on with MinerU's text. An uploaded image has no context lines (500): its one chunk is its own description, so there is no surrounding document to place it in. A type's actual step list is what `gata_map_ingestion_steps.steps` says; the optional column only marks which of its steps may be skipped.

Step ids are defined in `net.peaxy.gata.intake.ingestion.step.Steps`; SQL names the first and last with `gata_first_step()` and `gata_last_step()`, and `StepsTest` checks that the code, the catalog and the functions agree.

- `gata_map_ingestion_steps.optional_steps INTEGER[]`: a subset of `steps`, never containing the first or last step (checked).
- `gata_ingestion_runs.optional_steps INTEGER[]`: copied with `steps` when the run is created and when a refresh copies the current step list, so changing a type does not change runs already under way.

## 2. What a step result means to the worker

Step handlers return the same `StepResult` as now. `Done` carries the step's item counts (section 3). The worker decides what each result means from the result and from whether the step is optional:

| Handler returns | Required step | Optional step |
|---|---|---|
| `Done`, no failed items | step DONE, run moves on | step DONE, run moves on |
| `Done`, some failed items | step PARTIAL, run moves on | step PARTIAL, run moves on |
| `Paused` (service does not answer) | service paused, run waits without using the attempt | the same |
| `Retry` (server or environment problem) | retried; after the last attempt the run is FAILED | the same: retried, then the run is FAILED |
| `Fail` (this document cannot be processed by the step) | the run is FAILED | step SKIPPED, run moves on |

`Paused(service, reason)` means the service did not answer at all: connection refused, 429 or 5xx after the client's retries (`LlmException.Unavailable` that is not `TimedOut`), or no MinerU server answering (`MineruException.Unavailable`). The attempt is closed with outcome `PAUSED` and no step result is written. A run paused `gata.worker.services.max-pauses-per-step` times (default 10) at the same step is retried instead, so a server that answers its probe but fails every request of one document cannot hold that document forever.

`Retry` always means the server or the environment: too many timeouts in a row (`LlmException.TimedOut`), object store errors, a step that found its input changed during the attempt. `Fail` always means this document: a content list that cannot be read, a profile that does not apply.

Every model step treats a timeout the same way (`TimeoutStreak`): one timed-out call is its item's failure (kind TIMED_OUT, recorded like any other), and the step goes on; `gata.llm.items.max-consecutive-timeouts` items in a row (default 3) timing out with no answer between them is a server or gateway problem, and the step stops with Retry (the streak throws `TimedOut`, so it does not pause the server: a server that answers slowly is up). Each step reports the items that timed out as `timedOut` in its details.

A SKIPPED step leaves the run's `step_status` DONE, so the claim query moves the run to the next step unchanged. The skip is recorded in the step results (section 3) and the attempt is closed with the outcome `SKIPPED` in `gata_ingestion_step_log`.

Later steps work with whatever an optional step left: chunking without image or table descriptions, embedding without questions. Each step treats a missing result the way it already treats a FAILED item.

### Run completion

A run is **complete** at step 1000: `completed_at` is set and the run becomes the document's active run (unless the document already points to a run of a newer version). A complete run whose results include a PARTIAL or SKIPPED step is complete **with gaps**. It is searchable at once, and a refresh fills the gaps later (section 6).

`gata_run_status.state` is `COMPLETED_WITH_GAPS` for such a run, `COMPLETED` otherwise, and `gata_run_status.gap_steps` lists the PARTIAL and SKIPPED steps.

## 3. Step results

One row per run and step: where the run stands, not how it got there. Attempts stay in `gata_ingestion_step_log`; step-specific numbers stay in the attempt's `details`.

```sql
gata_run_step_results (
    ingestion_run_id UUID    NOT NULL REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    step             INTEGER NOT NULL REFERENCES gata_ingestion_steps (id),
    status           VARCHAR(10) NOT NULL,      -- DONE, PARTIAL, SKIPPED, FAILED
    attempt_id       UUID,                      -- the step log attempt that wrote the row
    items_total      INTEGER,                   -- NULL for steps without items (200, 210, 400, 1000)
    items_ok         INTEGER,
    items_failed     INTEGER,
    items_skipped    INTEGER,                   -- left out on purpose: too short, too small, kind not selected
    coverage         NUMERIC(5, 4) GENERATED ALWAYS AS (...) STORED,
                                                -- items_ok / (items_total - items_skipped); 1 when nothing was meant
                                                -- to be processed; NULL without items
    error            TEXT,                      -- reason of a SKIPPED or FAILED step; first item error of a PARTIAL one
    details          JSONB,                     -- step-specific numbers (timedOut, reused, kept)
    updated          TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (ingestion_run_id, step)
)
```

Checks keep the row consistent: the four counts are all set or all NULL, none negative and their sum at most `items_total`; `error` is set exactly when the status is not DONE; a PARTIAL row has failed items. An index on `(step, status)` serves the metrics and gap queries.

- **Coverage** counts only items the step meant to process. A chunk below `minTokens` gets no questions by design; that is `items_skipped`, not a gap. A step with nothing to do (no images in a document) has `coverage` 1. The database computes it, so it cannot disagree with the counts.
- **Counts are the run's, not the attempt's.** A question set reused from an earlier run or kept from an earlier attempt counts as OK. Step 600 already knows these totals (`QuestionRepository.totals`); every model step reports the same four numbers.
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
    call_no          SMALLINT NOT NULL,         -- 1 for the first call, 2 for the retry with another seed
    kind             VARCHAR(20) NOT NULL,      -- TRUNCATED, INVALID_JSON, NO_USABLE_ANSWER, REJECTED, TIMED_OUT
    error            TEXT    NOT NULL,
    model            VARCHAR(200) NOT NULL,     -- the model the request named
    prompt_version   VARCHAR(64)  NOT NULL,
    server           VARCHAR(500) NOT NULL,     -- base URL the request went to, including /v1
    request          JSONB   NOT NULL,          -- the /chat/completions body as sent, images replaced (below)
    images           JSONB   NOT NULL DEFAULT '{}'::jsonb,  -- placeholder -> {key, mimeType, bytes}
    response         JSONB,                     -- NULL when nothing came back (timeout)
    duration_ms      BIGINT  NOT NULL,
    created          TIMESTAMPTZ NOT NULL DEFAULT now()
)
```

`chunk_id` references `gata_chunks` with `ON DELETE CASCADE`, so a refresh from chunking takes the records of the old chunks with it. `(ingestion_run_id, step, item_key, call_no)` is unique; its index serves lookups by run, step and item. Further indexes: `(chunk_id)`, `(step, kind, model)` for cross-project analysis.

### What is stored

- **One row per failed call.** A cut-off call and its retry with another seed are two rows (`call_no` 1 and 2): the two calls failed differently, and comparing models needs both.
- **The request as sent.** `LlmService` builds the body, sends it, and attaches it to the result: `LlmException` and `Completion` both carry an `LlmCall` (server, request body, response, duration). So a failure found after a successful call ("no usable question") is recorded as faithfully as one the server caused. The seed and temperature of a retry are in the body.
- **Kinds come from types, not messages.** `FailedCall.kindOf` maps `Truncated` to TRUNCATED, a rejection caused by the JSON parser to INVALID_JSON, and other rejections to REJECTED; `TimedOut` is TIMED_OUT, and a step's own check of a good answer is NO_USABLE_ANSWER.
- **The response, whole.** `finish_reason`, `usage`, the full `content` and the full `reasoning_content`. Both are bounded by the call's `max_tokens`, so a runaway generation is at most a few tens of kilobytes, and its whole text is what shows the loop.
- **Images by reference.** A vision request carries images as base64 data URLs of up to `max-image-size` (20 MB); base64 does not compress. The stored request has a placeholder in place of each image, `gata-image:sha256:<hex>`, and `images` maps each placeholder to the object key the step read it from. The API puts the images back (section 5).
- **Item keys** are stable across attempts and refreshes of the run: the chunk id for CHUNK, `element:<index>` for IMAGE and TABLE, `table:<id>:page:<idx>` for TABLE_PAGE.

### Lifetime

Rows are the run's: deleted with the run (cascade), and deleted for an item when the item later succeeds, so the table holds what is **still** failed, as the item tables do. When an item fails again, its rows are replaced by the new attempt's calls.

`LlmFailureRepository` (intake, `net.peaxy.gata.intake.llm.failure`) is the one way in. Each step calls it from the repository method that stores the item's result, in that method's transaction, so the failure records and the item tables never disagree:

- `replace(runId, step, ItemRef, promptVersion, List<FailedCall>, imageKeys)` when the item fails: the item's earlier rows go, one row per failed call is written.
- `clear(runId, step, itemKey)`, `clearChunks(step, chunkIds)`, `clearStep(runId, step)` wherever the step deletes results: on success, when a plan drops items, when a step's results are all deleted.

A step collects its item's `FailedCall`s (kind, error, `LlmCall`) as it works; a step's outcome record carries them to the repository (`QuestionGenerator.Failure.calls`). `ItemRef` is built by the step: `ItemRef.chunk(chunkId, label)` with `QuestionStepHandler.label`, `ItemRef.image`, `ItemRef.table`, `ItemRef.tablePage`. `imageKeys` maps each image's SHA-256 to the object key the step read it from.

### What is not stored

Calls that never reached a model (a missing image file) have no request; they stay as the item's FAILED row only. Server problems that stop or pause the step (section 2) are attempts, not item failures, and stay in the step log; the chunk they were on is named in the attempt's error.

## 5. Failure API

All under `/api/v1`, read-only, with the access rule of the run or project. The request contains the document's text, so it is exactly as visible as the document's chunks.

| Endpoint | Access | Returns |
|---|---|---|
| `GET /runs/{runId}/llm-failures?step=&kind=` | `@Access(RUN, runId, READ)` | List: id, step, item type, label, chunk id, call no, kind, error, model, created |
| `GET /runs/{runId}/llm-failures/{failureId}` | `@Access(RUN, runId, READ)` | The full record, request and response included, images as placeholders |
| `GET /runs/{runId}/llm-failures/{failureId}/request?model=&inlineImages=true` | `@Access(RUN, runId, READ)` | Only the request body, ready to POST to any OpenAI-compatible `/v1/chat/completions` |
| `GET /projects/{projectId}/llm-failures?step=&kind=&model=&limit=&before=` | `@Access(PROJECT, projectId, READ)` | The list for every run of the project's documents, newest first: `{failures, next}`, where `next` is the `before` of the next page (null on the last). `limit` 1 to 500, default 50 |

- `model` replaces only the `model` field. Prompt, schema and sampling stay as sent, so a run against another model is a fair comparison.
- `inlineImages=true` (the default) reads each referenced object and writes the data URL back into the body. An object no longer in the store, or an image recorded without its key, is a 409; `inlineImages=false` still returns the request, images as placeholders.
- Every run's failures are listed, not only active runs': a run that FAILED or is being redone is where failures are most often looked for.
- A failure id that is not of the run in the path is 404, so a run key cannot read another run's failures by guessing ids.

`gata-in llm replay` takes a project or run (`--project`, `--run`), a target server (`--server`) and an optional model (`--model`), sends each failed request there, and prints per failure the original kind and what the target returned: OK, TRUNCATED, INVALID_JSON, MISSING_FIELDS (valid JSON without a property the schema requires), EMPTY, an HTTP status, TIMEOUT or ERROR, with `finish_reason`, tokens and time. Requests are forwarded as the bytes GATA returns, never re-serialized, and the target gets only its own Bearer token (`--target-api-key`), never the GATA key; `--save-to` keeps each request and response as files. It is how a model is evaluated on the failures before it is switched to.

## 6. Status, metrics and gap filling

- **Run status** (`GET /runs/{runId}`) has `completeness` (`COMPLETE`, `COMPLETE_WITH_GAPS`, or null before step 1000) and `results`: every result row (`RunStepResult`) with its counts, coverage and error, next to `steps`, the attempts.
- **Pipeline status** counts `COMPLETED_WITH_GAPS` runs apart from `COMPLETED`; `?state=COMPLETED_WITH_GAPS` lists them with their `gapSteps`, `open=true` leaves out both completed states, and `GET /pipeline/runs/{runId}` shows each step's `result` beside its timing. `gata-in pipeline watch` prints a line when there are runs with gaps.
- **Metrics**: `overview.runs.completedWithGaps`; `metrics/coverage`, per step the runs DONE, PARTIAL, SKIPPED and FAILED, the average coverage and the runs below 1; `metrics/model-failures`, failed calls grouped by step, kind and model. Both read the views `gata_step_result_facts` and `gata_llm_failure_facts` (`claude/metrics.md`).
- **Filling gaps.** `POST /projects/{projectId}/refresh?fromStep=&mode=FAILED&onlyGaps=true` refreshes only the active runs whose result for `fromStep` is PARTIAL or SKIPPED; the others are listed as skipped with the result they have. Mode FAILED redoes only failed and missing items, so a refresh of a run with three failed chunks makes three model calls, then re-embeds what changed. `gata-in pipeline fill-gaps` makes the call and, with `--wait`, prints each run's new result for the step.

## 7. Errors people read

Every error that is about an item names it, in the step log, the run's `error`, logs and failure records alike: the item label, and the id that finds it (chunk id, element index and page, table id). Times are written with `Durations` (`claude/wait-times/`): the time of the failing call, and for retried calls the number of tries and the total.
