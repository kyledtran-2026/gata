# Step outcomes: implementation plan

Implements `claude/step-outcomes.md`. Each stage compiles, passes its tests and can be deployed on its own; later stages build on earlier ones. Step ids are the spread ones (`Steps`: 100 upload, 200 and 210 parsing, 300 images, 310 table pages, 320 tables, 400 chunking, 500 context lines, 600 questions, 700 embedding, 1000 completed). The schema is the squashed baseline (V1_01 to V1_10 and `R__views.sql`) on an empty database, so the tables of stages 2 and 4 are part of it rather than migrations of their own.

## Stage 0: land the pending changes

- `Durations`, the timing in `OpenAiCompatibleClient` errors, `IngestionWorker`'s "over X", `RunRepository.timeSinceFirstAttempt`.
- `LlmException.TimedOut`, no client retry on timeouts, step 60's per-chunk timeouts and `max-consecutive-timeouts`.
- Tests: `DurationsTest`, `OpenAiCompatibleClientTimeoutTest`, `QuestionStepHandlerLabelTest`.
- Done when: the 567 operator's manual run fails or finishes with errors that name tries, times and chunks.

## Stage 1: capture the call

The model layer keeps what it sent and what came back, without storing anything yet.

- Core: `LlmCall(String path, Map<String, Object> request, @Nullable CallResponse response, Duration duration)`, `CallResponse(finishReason, promptTokens, completionTokens, content, reasoningContent)`.
- `LlmException` carries `@Nullable LlmCall call()`, set once by `LlmService` before the exception leaves it (`attach`, like `addSuppressed`; the exception classes stay sealed and immutable otherwise).
- `LlmService.Completion` carries `LlmCall call()`, so failures found after a good call (no usable question, unusable description) have the request too.
- Vision messages: `LlmService` replaces each data URL in the captured copy with `gata-image:sha256:<hex>` and returns the placeholder-to-bytes digest list; the step maps digests to object keys.
- Tests: the captured body equals what was sent (seed and temperature of a retry included); a vision call's captured body holds no base64; content and reasoning of a cut-off call are kept whole.

## Stage 2: store failures

- `gata_llm_failures` (in the baseline) with its indexes and a COMMENT on the table and every column.
- `LlmFailureRepository` (JdbcClient) with `replace` and the `clear` methods; `ItemRef` with a factory per item type; `FailedCall` with the kind mapping.
- Wire in, one step at a time, each with its tests:
  1. Step 600 questions (done): each failed call recorded (both calls of a cut-off and retry, and timeouts), cleared with the set. `QuestionGenerator.Failure` carries the calls.
  2. Step 320 table descriptions (done): records keyed by the table's element, cleared on a description, a skip, or the table no longer being found.
  3. Step 300 image descriptions (done): records keyed by the image's element, image keys into `images`; a timed-out image is stored as FAILED and the step goes on (`TimeoutStreak`).
  4. Step 310 table page reads (done): records keyed by the page's own element (`element:<index>`); the page image's key goes into `images`, except for a page turned 90° or 270°, whose image is made in memory and has no key.
  5. Step 500 context lines (done): records cleared with a DONE or removed line; a line too long for the embedding model is a limit of the chunk and records nothing.
- `ItemLabels.chunk` names a chunk the same way in every step (steps 500 and 600 use it).
- Done when: a forced cut-off (a test model server answering `finish_reason: length`) leaves two rows for the chunk, and a later success removes them.

## Stage 3: failure API and replay (done: `claude/step-outcomes/stage3/`; replay is `gata-in llm replay`)

- `LlmFailureController` with the four endpoints, `@Access` annotations (`AccessRegistryTest` checks them), ProblemDetail for 404 and 409.
- `LlmFailureService`: id-in-run check, `model` override, image inlining from `ObjectStoreService`.
- springdoc descriptions for the endpoints.
- `gata-in llm replay` (`claude/gata-in-plan.md`): sends each failure's request to a target server and model, prints a table of original kind vs result.
- Tests: access per key level, a failure of another run is 404, `model` override changes only `model`, inlined images equal the stored objects.

## Stage 4: optional steps and step results (done)

- Schema (in the baseline): `gata_map_ingestion_steps.optional_steps` with the defaults of the design's table and its subset check; `gata_ingestion_runs.optional_steps`; `gata_run_step_results` with generated coverage; `SKIPPED` in the step log's outcome and status checks.
- `IngestionRepository.insertRun` and the refresh copy `optional_steps` with `steps`.
- `ItemCounts` record; `StepResult.Done` gains `@Nullable ItemCounts items`; steps 300, 310, 320, 500, 600, 700 report their counts (run totals, reused and kept items counted as OK). The example error of a PARTIAL step is the first failed item in document order (`firstError` on each step's repository).
  - 300: images described, skipped (too small), failed. 310: pages read, failed. 320: every table; drawings, layout and incomplete grids are skipped.
  - 500: every chunk; chunks the settings leave out are skipped; a line too long for the embedding model counts as failed. 600: every chunk; kinds not selected and short chunks are skipped. 700: every vector, all OK.
- Tests: `ItemCountsTest`, `TableItemCountsTest`, step 300's counts in `ImageDescriptionStepHandlerTest`.

## Stage 5: the worker acts on it (done, except the last test)

- `StepDecision.of` is the design's decision table as a pure function; `RunRepository.close` carries it out in one transaction (attempt, run, result row). `Done` with failed items is PARTIAL; `Fail` on an optional step (`ClaimedRun.optional`, from the claim) closes the attempt as `SKIPPED`, marks the step DONE and writes a SKIPPED result; `Retry` writes no row until the last attempt, which writes FAILED. A run whose worker kept dying (`failExhausted`) gets a FAILED row too.
- Refresh and retrigger delete the results from their step on, in the same statement as the run update.
- Downstream steps already treat a missing result like a FAILED item (chunking without descriptions, embedding without questions); nothing to add.
- Tests: `StepDecisionTest`, one test per cell. The end-to-end case (a document whose step 320 fails ends COMPLETED_WITH_GAPS and active) is in stage 8's integration test.

## Stage 6: status and metrics (done)

- `gata_run_status`: `COMPLETED_WITH_GAPS` state and `gap_steps`; `gata_run_facts`: `gap_steps`, `has_gaps`; new views `gata_step_result_facts`, `gata_llm_failure_facts`.
- `RunStepResult` (with the status enum the worker uses) and `Completeness` in `ingestion.model`. `RunStatus` gains `completeness` and `results`; the pipeline's `Run` gains `gapSteps`, `StepTime` gains `result`; `State.isCompleted()` covers both completed states in the summary and the `open` filter.
- `gata-in pipeline watch` prints a line when runs completed with gaps.
- Metrics: `overview.runs.completedWithGaps`, `metrics/coverage`, `metrics/model-failures`; `claude/metrics.md` updated.
- Tests: `CompletenessTest`, the summary test with gaps, `MetricsServiceTest` for model failures. The new SQL was run on Postgres against sample rows.

## Stage 7: filling gaps, docs (done)

- `onlyGaps=true` on the project refresh: `RunRefreshRepository.projectDocuments(projectId, step)` brings each active run's result for the step, and runs without a PARTIAL or SKIPPED result are skipped with the result they have. `ProjectRefresh.onlyGaps` echoes the flag. Test: `RunRefreshServiceTest.onlyGapsTakesTheRunsWhoseStepIsPartialOrSkipped`.
- `gata-in pipeline fill-gaps`: the gap refresh for one step of a project, with `--wait` printing each run's new completeness and result.
- `claude/dev-runbook.md` section 14: required and optional steps, reading step results, the failure API, failure kinds and fixes, the replay script, filling gaps; section 13: the "Gave up after N attempts over X" and "did not finish after" messages.
- `StepResult` and `AttemptOutcome` javadoc say what Retry and Fail mean for optional steps. The step handlers' Errors paragraphs already match. `claude/modules.md` already describes `LlmCall`.
- `claude/chunking.md`, `claude/chunk-quality.md` (step 500's errors and result) and `claude/table-reextraction.md` (step 310's errors, failed calls and result) use the current step ids and migration names.

## Stage 8: verification

- `StepOutcomesIntegrationTest` (tagged `integration`, package `ingestion.worker`): a stub chat server in the test cuts off one chunk (twice: the call and its retry) and answers another after the request timeout, and answers the rest. A five-section txt file (step 210, no MinerU) runs through the real worker and embedding server. It checks that:
  - the run completes with gaps and is the document's active run; `gata_run_status` says COMPLETED_WITH_GAPS with gap step 600;
  - step 600 is PARTIAL with 2 failed items, the coverage below 1, and the cut-off as its error; step 700 is DONE;
  - `gata_llm_failures` holds 2 TRUNCATED calls (call 1 and 2) for one chunk and 1 TIMED_OUT for the other; the stored request is a body the stub received; the failure API's request replays it and the stub cuts it off again;
  - after the stub is "fixed", `refreshProject(..., FAILED, onlyGaps=true)` takes the run, the stub sees exactly 2 calls, and the run ends COMPLETE with step 600 DONE at coverage 1 and no failure records.

  It runs against the development database, so it is skipped while runs are waiting there, and needs no other GATA instance running. Its customer is purged afterwards.
  ```powershell
  mvn test -pl gata-intake -am -Pintegration "-Dtest=StepOutcomesIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false"
  ```
- Re-run the 567 operator's manual against the real server after the load balancer timeout is raised (`POST .../documents?incrementRun=true`), then compare coverage per step with the earlier runs:
  ```sql
  SELECT r.run_no, f.step, f.step_code, f.status, f.items_total, f.items_ok, f.items_failed, f.items_skipped, f.coverage
  FROM gata_step_result_facts f
  JOIN gata_ingestion_runs r ON r.id = f.run_id
  WHERE f.document_id = :documentId
  ORDER BY r.run_no, f.step;
  ```
  Runs from before the step results existed have no rows; their item tables still give the counts (`claude/scripts/baseline-runs.sql`). A PARTIAL step's failed calls are in `GET /runs/{runId}/llm-failures?step=`, and `metrics/model-failures?projectId=` groups them by kind and model.
