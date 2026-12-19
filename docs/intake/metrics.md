# Ingestion metrics

What GATA-IN measures about its own ingestion, how each number is defined, and the pages and endpoints that show them. The live state of runs in flight is the pipeline status API (`/api/v1/pipeline`); this document covers everything measured **over a period**: volume, time, and failures, broken down by customer, project, step, and model.

## Pages

| Page | Question it answers | Endpoints | Refresh |
|---|---|---|---|
| **Operations dashboard** | What is happening now, and is today normal? | `pipeline/summary`, `pipeline/active`, `metrics/overview` (today), `metrics/throughput?bucket=HOUR` (last 24 h) | 10 s for pipeline, 60 s for metrics |
| **Improvement** | Where does the time go, what fails most, what should we fix next? | `metrics/overview`, `metrics/steps`, `metrics/coverage`, `metrics/failures`, `metrics/model-failures`, `metrics/slowest`, `metrics/models` | On demand, period picker (default 7 days) |
| **Tenants** | How much has each customer and project put through, and how did it go? | `metrics/tenants`, `metrics/throughput?bucket=DAY` per project | On demand |
| **Run detail** (exists) | What happened to this one run? | `pipeline/runs/{id}`, `pipeline/runs/{id}/attempts` | 10 s while open |

Every row on the Improvement and Tenants pages links down: a failure group to its `sampleRunId`, a slow run to its run detail, a project row to the same pages filtered by `projectId`.

### Operations dashboard

- Tiles from `pipeline/summary`: running, queued, retry wait, held, failed, completed with gaps (now).
- Tiles from `metrics/overview` for today: runs started, completed (of which with gaps), failed, success %, median run time.
- Bar per step from `pipeline/summary.steps`: running and queued against the worker limit, the place a bottleneck shows first.
- Table from `pipeline/active`: attempts running now, with item progress, time since the last item, and an expired lease flagged.
- Line from `metrics/throughput?bucket=HOUR` over the last 24 hours: started, completed, failed.

### Improvement page

1. **Headline**: `overview` for the period, with the same tiles for the period before it (a second call with the earlier dates) so a change shows as a trend.
2. **Where the time goes**: `steps`, as one stacked bar of `sharePercent` and a table with p50 / p95 / max per step and `secondsPerPage`. A step whose share is large *and* whose seconds per page is high is the first place to optimize.
3. **What fails**: `failures?limit=10`, the top 10 distinct failures. Columns: rank, step, signature, occurrences, share, terminal, runs, documents, last seen. `terminal > 0` means the failure stopped runs and needed a person; a high count with `terminal = 0` means retries are absorbing it at the cost of time.
4. **Retries by step**: from `steps`, `retry + gaveUp + fail` against `done`. A step that needs several attempts per success wastes worker time even when it eventually succeeds.
5. **Slowest runs**: `slowest?sort=PER_PAGE&outcome=COMPLETED`, outliers once document length is taken out, with the step each spent longest in.
6. **Model cost**: `models`, model time per item kind and model, with p50 / p95 per call and items still failed.
7. **Coverage**: `coverage`, per step the runs DONE, PARTIAL, SKIPPED and FAILED, the average coverage and the runs below 1. A step with many runs below 1 is where a gap refresh pays, and where a better model or prompt would help most.
8. **Model failures**: `model-failures`, failed calls by step, kind and model. Many TRUNCATED calls for one model point at a repetition loop or a max-tokens too low; TIMED_OUT at a gateway timeout below what the items need. The failure API (`claude/step-outcomes.md`, section 5) and `gata-in llm replay` take it from there.

## Metric catalog

### Volume

| Metric | Definition | Source |
|---|---|---|
| Runs started | Runs created in the period | `overview.runs.started`, `throughput[].started`, `tenants` |
| Runs completed / failed / open | Of the runs started in the period, where each stands now | `overview.runs` |
| Completed with gaps | Completed runs with a PARTIAL or SKIPPED step result; counted in completed too | `overview.runs.completedWithGaps` |
| Completed / failed per bucket | Runs that ended in the bucket, whenever they started | `throughput[]` |
| Success % | completed ÷ (completed + failed); open runs are left out | `overview.runs.successPercent` |
| Documents | Distinct documents among the runs started | `overview.runs.documents` |
| Bytes in | Size of the versions the runs process | `overview.runs.bytes`, `tenants` |
| Pages, chunks | Of the completed runs | `overview.runs`, `throughput[].pagesCompleted`, `tenants` |
| Documents, searchable | Inventory now: ACTIVE documents, and those with a completed run | `tenants` |
| Model items | Images, table pages, tables, context lines, question sets written in the period | `overview.items`, `models` |

### Time

| Metric | Definition | Source |
|---|---|---|
| Run wall clock | Creation to completion (p50, p95, max over completed runs) | `overview.completedRunTimes` |
| Processing time | Time in step attempts, retries included: what workers spent | `overview.completedRunTimes.avgProcessingSeconds`, `slowest`, `tenants` |
| Waiting time | Wall clock minus processing: queued for a worker slot or a lane, retry backoff, waiting for a paused service, held | `overview.completedRunTimes.avgWaitingSeconds`, `slowest` |
| Seconds per page | Processing ÷ pages, over completed runs with pages | `overview`, `steps[]`, `slowest` |
| Step attempt time | All attempts of a step, failed ones included, and its share of all steps | `steps[].attemptSeconds`, `sharePercent` |
| Step duration | p50 / p95 / max of the attempts that finished the step | `steps[]` |
| Model time | Time in model calls, per step, item kind and model; p50 / p95 per call | `steps[].items`, `models` |

### Reliability

| Metric | Definition | Source |
|---|---|---|
| Attempt outcomes | DONE, RETRY, GAVE_UP, FAIL, LEASE_LOST, INTERRUPTED (see below); SKIPPED and PAUSED attempts are in the `attempts` total without a column of their own | `overview.attempts`, `steps[]` |
| Problem % | (RETRY + GAVE_UP + FAIL) ÷ finished attempts that were not infrastructure | `overview.attempts.problemPercent` |
| Terminal failures | Attempts that stopped a run (FAIL, GAVE_UP) | `steps[]`, `failures[].terminal` |
| Top distinct failures | Failures grouped by step and error signature, most frequent first | `failures` |
| Items still failed | Model items whose latest result is FAILED | `overview.items.failed`, `models[].failed`, `failures?source=ITEM` |
| Step results | Per step, runs whose result is DONE, PARTIAL, SKIPPED or FAILED | `coverage[]` |
| Coverage | Items OK ÷ items meant to be processed (total minus skipped), per run, then averaged over runs (`avgCoverage`) and pooled over items (`itemCoverage`); runs below 1 (`belowFull`) | `coverage[]` |
| Failed model calls | Calls still recorded in `gata_llm_failures`, by step, kind and model; items are distinct run and item, so a cut-off item and its retry are 2 calls and 1 item | `model-failures` |
| Service outages | Per service (MinerU, chat, vision, embedding), the pauses in the period, the seconds paused inside it, the longest pause, and whether one is going on. Platform-wide, so not narrowed by `customerId` or `projectId`, and platform keys only | `GET /api/v1/services/outages` |

## Definitions

### Scope and period

Every endpoint takes `from` (inclusive) and `to` (exclusive) as ISO-8601 instants, default the last 7 days and at most 400 days, and optionally `customerId` or `projectId`. Soft-deleted customers and projects are never counted. What falls in the period depends on what is counted:

| Counted | Falls in the period by |
|---|---|
| Runs (overview, tenants, slowest) and their step results (coverage) | `created` of the run |
| Finished runs (throughput completed / failed) | `ended_at`: completion, or when the run was marked FAILED |
| Step attempts (steps, attempt totals, attempt failures) | `started_at` |
| Model items (models, item totals, item failures) | when the result was written |
| Failed model calls (model-failures) | when the call failed |

So the overview answers "of the runs started this week, how did they go", and throughput answers "how much finished each day". Throughput buckets are UTC hours, days, or weeks starting Monday; the first bucket may start before `from`.

### Attempt outcomes

Each step attempt in `gata_ingestion_step_log` records its `outcome`:

| Outcome | Meaning | Counts as |
|---|---|---|
| `DONE` | The step finished | success |
| `SKIPPED` | An optional step could not process this document; the run went on | success with a gap |
| `RETRY` | A temporary problem; the step runs again after a backoff | problem, recovered or not yet |
| `GAVE_UP` | A temporary problem at the last allowed attempt; the run FAILED | problem, terminal |
| `FAIL` | A permanent problem; the run FAILED | problem, terminal |
| `LEASE_LOST` | The worker stopped heartbeating, or another worker took the run | infrastructure |
| `INTERRUPTED` | The instance shut down and gave the run back | infrastructure |
| `PAUSED` | A service the step needs did not answer; the service was paused and the run given back without counting the attempt | infrastructure |

Infrastructure outcomes are left out of the failure ranking and the problem percentage by default (`failures?infrastructure=true` includes them), so restarting GATA or stopping a model server during development does not look like a document problem. How long each service was out is in `GET /api/v1/services/outages`. A run failed by the poller after repeated lost leases ("Step N did not finish after M attempts") has no attempt of its own; its history shows as `LEASE_LOST` attempts.

### Error signatures

Failures are grouped by `gata_error_signature(error)`: the first line of the message with its variable parts replaced, so the same problem on different runs, pages, or URLs counts once.

| Part | Becomes | Example |
|---|---|---|
| URL | `<url>` | `from POST <url>` |
| UUID | `<id>` | `Run <id> step <n>` |
| Double-quoted value | `"…"` | `{"…":"…"}` |
| Path or object key (contains `/`) | `<path>` | `Image file not found: <path>` |
| Hex with a digit and a letter | `<hex>` | `MinerU task <hex> failed` |
| Number | `<n>` | `cut off at <n> tokens (element <n>, page <n>)` |

A 4xx or 5xx status is kept after `HTTP`, `status`, or `code`, or before its reason phrase, because `503 Service Unavailable` and `400 Bad Request` are different problems. The signature is computed when read, so improving the function regroups the whole history at once. Every group carries the newest original message and its run.

### Items still failed

The image, table, table page, context line, and question set tables keep only the latest result per item; a retry that succeeds replaces the failure. Item failures therefore show what is **still** failed, not every failure there has been. `gata_llm_failures` and the step results follow the same rule. Attempt failures are a full history.

### Pages

Pages come from the chunks of a run (last page any chunk covers, plus one). A run has pages once step 400 has written chunks; runs that failed earlier have none and are left out of per-page figures.

## Endpoints

All `GET`, under `/api/v1/metrics`, with the scope parameters above. 400 for a bad period, bucket count, enum value, or limit.

| Endpoint | Extra parameters | Returns |
|---|---|---|
| `overview` | — | `runs`, `completedRunTimes`, `attempts`, `items` |
| `throughput` | `bucket` = `HOUR` \| `DAY` (default) \| `WEEK`; at most 1,000 buckets | `points[]`: start, started, completed, failed, pagesCompleted, p50Seconds |
| `tenants` | — | `customers[]` with `totals` and `projects[]`, every live project including those without runs |
| `steps` | — | `attemptSeconds` and `steps[]`: outcomes, time, share, p50 / p95 / max, seconds per page, model items |
| `failures` | `source` = `ATTEMPT` \| `ITEM`, `step`, `infrastructure` (default false), `limit` 1–100 (default 10) | `occurrences` (all matching failures) and `top[]` |
| `slowest` | `sort` = `WALL_CLOCK` (default) \| `PROCESSING` \| `PER_PAGE`, `outcome` = `COMPLETED` \| `FAILED` \| `OPEN`, `limit` 1–100 (default 10) | `runs[]` with the step each spent longest in |
| `models` | — | `uses[]` per step, item kind, and model |
| `coverage` | — | `steps[]`: results, done, partial, skipped, failed, avgCoverage, belowFull, belowFullPercent, item counts, itemCoverage |
| `model-failures` | `step`, `limit` 1–100 (default 20) | `calls` (all matching failed calls) and `groups[]`: step, kind, model, calls, share, items, runs, documents, p50Ms, first and last seen |

Example, the top failures of one project in November:

```
GET /api/v1/metrics/failures?projectId=0198…&from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z
```

```json
{
  "occurrences": 41,
  "top": [
    {
      "rank": 1, "source": "ATTEMPT", "step": 300, "stepCode": "describe_images",
      "signature": "Vision model unavailable: 503 Service Unavailable from POST <url>",
      "occurrences": 17, "sharePercent": 41.5, "terminal": 2, "runs": 9, "documents": 9,
      "lastSeen": "2026-11-28T14:02:11Z", "sampleRunId": "0198…"
    }
  ]
}
```

## Database objects

`gata_ingestion_step_log.outcome` and `gata_run_step_results` are in `V1_05__sources_documents_runs.sql`, `gata_llm_failures` in `V1_08__chunks.sql`; the function and views are in `R__views.sql`:

| Object | What it is |
|---|---|
| `gata_ingestion_step_log.outcome` | How each attempt ended; NULL while RUNNING, checked against `status` |
| `gata_error_signature(text)` | The grouping function above |
| `gata_run_facts` | One row per run: tenant, outcome, failed step and error, created / ended, wall clock, in steps, waiting, attempts, chunks, pages, gap steps, has gaps |
| `gata_attempt_facts` | One row per attempt: tenant, step, outcome, terminal, infrastructure, duration, error signature |
| `gata_item_facts` | One row per model item: step, kind, status, model, model call, duration, tokens, error signature |
| `gata_step_result_facts` | One row per step result: tenant, step, status, item counts, coverage, error signature, the run's creation time |
| `gata_llm_failure_facts` | One row per failed model call: tenant, step, item type and key, call no, kind, model, duration, completion tokens |
| `gata_service_pauses`, `gata_service_status` | Finished service pauses, and the pauses going on now; read by `/services/outages` |

The API reads only these views, so psql gives the same numbers:

```sql
-- Top failures of the last 7 days
SELECT step_code, error_signature, count(*) AS n, count(*) FILTER (WHERE terminal) AS terminal
FROM gata_attempt_facts
WHERE status = 'FAILED' AND NOT infrastructure AND started_at > now() - interval '7 days'
GROUP BY 1, 2 ORDER BY n DESC LIMIT 10;

-- Runs below full coverage per step, of the runs started in the last 7 days
SELECT step_code, count(*) FILTER (WHERE coverage < 1) AS below_full, round(avg(coverage), 4) AS avg_coverage
FROM gata_step_result_facts
WHERE run_created > now() - interval '7 days'
GROUP BY step, step_code ORDER BY step;
```

## Access

With tenant-scoped keys (`claude/tenancy-plan.md`), every metrics endpoint is `@AnyKey`: a customer key gets its own customer whatever `customerId` says, a project key its own project, and a `customerId` or `projectId` the key cannot reach is 404, as the pipeline summary does.

## Code

Package `net.peaxy.gata.intake.metrics`: `MetricsController`, `MetricsService` (scope defaults and limits, step shares, nesting tenants), `MetricsRepository` (one SQL statement per query, filters written into the SQL so it can be pasted into psql), `Metrics` (request and response records). `AttemptOutcome` in the worker package, written by `IngestionWorker` through `RunRepository.finishAttempt`.
