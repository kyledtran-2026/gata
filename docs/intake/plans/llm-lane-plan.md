# Processing lanes and service pauses

GATA parses documents with MinerU one after another and runs the model steps of one document at a time, while MinerU keeps parsing the next ones. When a model server or MinerU is down, the work that needs it waits until the server answers again, and no run fails because of the outage.

## 1. Goals

- MinerU starts the next parse as soon as one finishes (step 200 concurrency 1).
- The model steps of a document run from start to end before the next document's model steps begin. The number of documents in the model steps at once is a setting.
- A model server never gets more requests than it can serve at once, from any caller: pipeline steps, test endpoints, split words.
- An unreachable service pauses only the steps that need it. Runs wait without using attempts, and the work starts again on its own when a probe finds the service back.
- More model capacity later means configuration only: a load balancer in front of several servers, a larger lane capacity, and more permits.

## 2. Concepts

**Lane.** A named set of steps that shares a resource, with a capacity: how many runs may be in the lane at once. A run enters the lane when the worker claims the first lane step of its own step list, and leaves when that list's last lane step is DONE. Steps between lane steps that call no model (400) are in the lane too, so another run cannot get into step 500 while this one chunks. A document type with no lane steps never enters the lane.

| Doc type | Steps | In the `llm` lane |
|---|---|---|
| pdf | 100, 200, 205, 215, 300, 310, 320, 400, 500, 600, 700, 1000 | 300 to 600 |
| docx, … | 100, 200, 215, 300, 310, 320, 400, 500, 600, 700, 1000 | 300 to 600 |
| png, jpg | 100, 300, 400, 600, 700, 1000 | 300 to 600 |
| md, csv, xlsx | 100, 210, 215, 320, 400, 500, 600, 700, 1000 | 320 to 600 |
| txt | 100, 210, 215, 400, 500, 600, 700, 1000 | 400 to 600 |

Step 700 (embedding) is outside the lane: the embedding server is a separate vLLM container, so run A embeds while run B is in its model steps. Steps 205 (`reread_text`) and 215 (`check_language`) call no service and run before the lane, so a document in the wrong language never takes a slot.

**Lane membership is stored on the run** (`gata_ingestion_runs.lane`), not derived from its position. A run gets it only through admission, so a retriggered or refreshed run that lands on a lane step waits its turn like any other.

| Run state | Holds a lane slot |
|---|---|
| RUNNING, PENDING, DONE between two lane steps | yes |
| PENDING because its service is paused | yes: the lane pauses with it |
| FAILED | no: `lane` is cleared |
| held at `hold_after_step` | no: `lane` is cleared, and release means admission again |
| refreshed (`POST /runs/{id}/refresh`) | no: `lane` is cleared, and reaching a lane step again means admission again |
| its project or customer disabled or deleted | only while its step is still running: the next admission clears `lane`, and enabling means admission again |

**Model-server limiter.** One fair semaphore per model server base URL, inside `LlmService`, so every chat and vision call waits in GATA rather than on the server. Chat and vision configured with the same URL share one semaphore.

**Service pause.** A service (MinerU, chat, vision, embedding) found unreachable is recorded as paused in `gata_service_status`. The worker claims no step that needs a paused service, and a probe resumes it.

## 3. Configuration

```yaml
gata:
  worker:
    lanes:
      llm:
        steps: [300, 310, 320, 400, 500, 600]
        capacity: ${LLM_LANE_CAPACITY:1}
    services:
      probe-interval: ${GATA_SERVICE_PROBE_INTERVAL:30s}          # first probe after a pause
      probe-max-interval: ${GATA_SERVICE_PROBE_MAX_INTERVAL:5m}   # probes back off to this
      probe-timeout: 10s           # time a probe waits for an answer
      max-pauses-per-step: 10      # then a further pause counts as a failed attempt
  llm:
    chat:
      max-concurrent-calls: ${CHAT_CONCURRENCY:1}
    vision:
      max-concurrent-calls: ${VISION_CONCURRENCY:1}
```

Startup fails when two lanes share a step, a lane names a step that is not in `gata_ingestion_steps`, or chat and vision have the same base URL with different `max-concurrent-calls`. `gata.questions.max-concurrent-calls`, `gata.context.max-concurrent-calls` and `gata.enrichment.image.max-concurrent-calls` are removed; the server limiter replaces them. `gata.extraction.table.max-concurrent-calls` goes the same way when `TableDescriber` moves to `withPermit`.

Scaling: put several vLLM servers behind the existing nginx (one upstream), set `max-concurrent-calls` to the total parallel slots, and raise `LLM_LANE_CAPACITY`. Model calls are independent requests, so no pinning to an instance is needed, unlike MinerU tasks.

## 4. Stages

Each stage builds, passes its tests, and leaves the pipeline working.

### Stage 1: one limiter per model server

- `ModelServerLimiter` (`net.peaxy.gata.intake.llm`): one fair `Semaphore` per normalized base URL, built at startup from `gata.llm.chat` and `gata.llm.vision` (`ModelSettings.maxConcurrentCalls`). `call(URI, Supplier<T>)` binds the held server to a `ScopedValue` for the duration of the work: a call to the same server inside it takes no second permit, and a call to another server inside it is refused with `IllegalStateException`, so no caller can hold one server's permit while waiting for another's.
- `LlmService.call` builds the request outside the permit and sends it holding one, so every caller (pipeline steps, previews, split words, test endpoints) is covered with no change of its own. The recorded `LlmCall` duration starts when the permit is held.
- `LlmService.withPermit(Role, Supplier<T>)` holds one permit for an item: `ImageDescriber`, `TableImageReader`, `QuestionGenerator` and `ContextGenerator` wrap an item's call and its retry in it, so a retry is not queued behind other items and the item's `durationMs` excludes time spent waiting.
- `VisionCallLimiter` and the semaphores of those four callers are removed. Their step handlers keep their virtual threads; the threads wait in the limiter.
- `TableDescriber` (step 320) keeps its own semaphore until it moves to `withPermit`; its calls already pass through the server limiter inside `LlmService`.
- `listModels` takes no permit: it is a probe and must answer while long generations hold the permits.

Tests: `ModelServerLimiterTest`: one URL with or without a trailing slash is one server; chat and vision on one URL with different values stop startup; never more calls at once than permits; a nested call to the same server takes no second permit; a nested call to another server is refused; waiters are served in arrival order; an interrupt while waiting is a `CancellationException`.

### Stage 2: lanes

**Schema** (`V1_05__sources_documents_runs.sql`, with a dev reset; see section 6):

- `gata_ingestion_runs.lane VARCHAR(40)` and `lane_entered_at TIMESTAMPTZ`, with comments.
- `gata_ingestion_runs_lane_ck`: both set or both NULL; the name matches `^[a-z][a-z0-9-]{0,39}$`; a FAILED or completed run holds no slot, so no bug can keep a lane full for good.
- `gata_ingestion_runs_lane_ix` on `lane` where it is set, for the occupancy count on every admission.
- `gata_claim_step(steps, current_step, step_status, next_attempt_at, lease_expires_at, hold_after_step)`, STABLE: the step a claim would run (the next step of a DONE run that is neither complete nor at its hold point, the current step of a due PENDING run or an expired RUNNING one), or NULL. The claim and the admission both use it, so the two cannot drift apart.

**Code** (`net.peaxy.gata.intake.ingestion.worker`):

- `Lane(name, steps, capacity)`: a record that refuses an empty step list, the first or last step, a capacity below 1, and a name the column cannot hold.
- `WorkerProperties.lanes`: `Map<String, LaneSettings>` (`steps`, `capacity` default 1). `Lanes` (a component) turns it into `Lane`s and refuses a step in two lanes; it answers `all()`, `find(name)`, `laneOf(step)`, `allSteps()` and `unknownSteps(mapped)`.
- `RunRepository`:
  - `claim(limit, workerId, lease, blockedSteps)` leaves out a run whose claim step is a lane step while `lane IS NULL`. `blockedSteps` are the steps without a free executor slot; stage 3 adds the steps of paused services.
  - Both claim only runs of live projects (`v_gata_live_projects`).
  - `admit(lane, limit, workerId, lease, blockedSteps)`, `@Transactional`: `pg_advisory_xact_lock(hashtextextended('gata.lane.<name>', 0))`, the slots of runs of projects that are not live given up, the lane's occupancy, then the claim of up to the free slots among runs with `lane IS NULL` whose claim step is a lane step, `ORDER BY created, id`, setting `lane` and `lane_entered_at`. Upload order decides; a retriggered or refreshed run, being older, goes before newer uploads.
  - `markDone` keeps the slot only when the run's next step is in its lane and the run is not stopping at its hold point there. `markFailed`, and so `failExhausted`, clear it. `markRetry` and `release` keep it, and so does an expired lease.
  - `clearUnknownLanes(names)`: at startup, the slots of lanes no longer configured are given up.
- `RunRefreshRepository.request` clears the slot, so a run refreshed back to parsing does not keep the lane full while it parses.
- `IngestionWorker`: each poll calls `admit` for every lane, then `claim`. At startup it refuses a lane step that no step list uses, clears unknown lanes, and logs each lane with its occupancy; an instance with the worker disabled touches no slots.

Tests: `LanesTest` (settings to lanes, a step in two lanes, first and last step, name and capacity, unknown steps, the step array literal). The claim and admission SQL were run against Postgres: three uploads parse at once and only the oldest enters step 300; a run in the lane is claimed normally through 600 and gives up its slot before 700; the next run enters as the slot frees; a FAILED run frees it; a run held at 300 gives up its slot and, released, goes back through admission at 310; plain text enters at 400; a retriggered run at a lane step waits for admission; a retried or released run keeps its slot; the CHECK refuses a FAILED run with a slot; three instances admitting at once let exactly one run in; capacity 2 lets two in.

### Stage 3: service pauses

**Schema** (`V1_05__sources_documents_runs.sql`, with a dev reset; see section 6):

- `gata_service_status (service, paused_at, last_error, next_probe_at, probe_failures)`, `service` the primary key, with `gata_service_status_service_ck` (`MINERU`, `CHAT`, `VISION`, `EMBEDDING`) and `gata_service_status_failures_ck`. A row means paused; resuming deletes it. Comments on the table and every column.
- `gata_ingestion_step_log_outcome_ck` accepts `PAUSED`, an outcome with status `FAILED` (the attempt did not finish its step). `gata_attempt_facts` (`R__views.sql`) counts it as infrastructure, like `LEASE_LOST` and `INTERRUPTED`.

**Code:**

- `ModelService` (`net.peaxy.gata.intake.ingestion.step`, added with `Step`): each `Step` names the service it calls (`Step.service()`): `MINERU` (parse_mineru), `VISION` (describe_images, reread_table_pages), `CHAT` (extract_tables, context_lines, questions), `EMBEDDING` (embed); `ModelService.steps()` lists them. Which service a step calls is part of the step's code, so the mapping is in the enum, not in the settings.
- `StepResult.Paused(ModelService service, String reason)`: the service did not answer at all. The model step handlers return it for `LlmException.Unavailable` (connection refused, 429, 5xx after the client's retries), and step 200 for `MineruException.Unavailable`. `LlmException.TimedOut` stays `Retry`: a server that answers slowly is up. `TimeoutStreak` throws `TimedOut`, so a streak of item timeouts retries the step rather than pausing the server.
- `StepDecision.of(result, optional, attempt, maxAttempts, pauses, maxPauses, over)`: `Paused` gives outcome `PAUSED`, run action `PAUSE`, no step result row, at any attempt and for optional steps too. Once the run's step has been paused `max-pauses-per-step` times, a further pause is decided as a `Retry`, so a server that answers probes but fails every request of one document cannot hold that document forever.
- `ServiceStatusRepository`: `pause` (an upsert that keeps the first `paused_at` and `next_probe_at` and reports whether it started the pause), `paused`, `all`, `claimDue(hold)` (one `UPDATE … WHERE next_probe_at <= now() RETURNING`, moving the next probe ahead first, so of several instances only one probes a service), `probeFailed`, and `resume` (deletes the row and makes the runs waiting at the service's steps claimable now, in one transaction).
- `ServiceProbes`: chat and vision `LlmService.listModels`, embedding `GET /models` on its own client, MinerU `MineruService.health()` (any healthy server). Any answer is up, an error status included; only no answer keeps a service paused. Probes take no model-server permit. `sameServer(service)`: services whose base URL is the same, so chat and vision on one URL pause together.
- `ServiceMonitor`: `pause(service, error)` pauses the service and those on the same server and returns the wait until the next probe; `probeDue()` probes the due services, resumes those that answer and backs off the others (`probe-interval` doubled per failed probe, up to `probe-max-interval`); `blockedSteps()` the steps of paused services.
- `RunRepository`: `close` with `PAUSE` calls `markPaused`: PENDING, `attempts = greatest(attempts - 1, 0)`, `next_attempt_at` the service's next probe; the lane slot stays. `pauses(runId, step)` counts the step's `PAUSED` attempts.
- `IngestionWorker.pollOnce` probes due services first, then adds the steps of paused services to the blocked steps for admission and claim. `apply` pauses the service before the run is given back, so no poll in between claims it again.
- `WorkerProperties.services` (`probe-interval`, `probe-max-interval`, `probe-timeout`, `max-pauses-per-step`).
- Logs: one WARN when a service pauses, one INFO when it resumes with how long it was down, one INFO per run that waits; failed probes at DEBUG.

Tests: `ModelServiceTest` (the step mapping, steps without a service, no step in two services); `StepDecisionPauseTest` (a pause has no result row and status FAILED, pauses at the last attempt and for optional steps, the pause limit turns a pause into a retry and at the last attempt into a give-up, the probe backoff). The service and run SQL were run against Postgres: a second pause keeps the first pause time and probe time and reports that it did not start the pause; only a due service is claimed for a probe, and claiming moves its probe ahead; a paused run is PENDING with its attempt given back and its lane kept; `pauses` counts only that step's `PAUSED` attempts; resuming makes the waiting runs at the service's steps due and leaves the others; the CHECK refuses an unknown service.

### Stage 4: visibility

**Who sees what.** Server URLs, server errors and other tenants' runs describe the platform, so the full views are `@PlatformOnly`. A project sees its own share: its runs in and waiting for each lane, which services are paused, and for a run, its lane, queue position and the paused service it waits for.

**Schema:**

- `gata_service_pauses (id, service, paused_at, resumed_at, probe_failures, last_error)` in `V1_05`, with `gata_service_pauses_service_ck`, `gata_service_pauses_period_ck` (`resumed_at >= paused_at`), `gata_service_pauses_resumed_ix`, and comments. `ServiceStatusRepository.resume` moves the `gata_service_status` row there in one statement, so every finished pause is kept for the outage report.
- `v_gata_ingestion_details` gets `lane` and `lane_entered_at`.

**API** (`ServiceController`, `net.peaxy.gata.intake.ingestion.worker`, all `@PlatformOnly`):

- `GET /api/v1/services`: every service with its steps and URLs (MinerU: the router or each instance) and, when paused, since when, the last error, the next probe, and the failed probes.
- `POST /api/v1/services/{service}/resume`: the name in any letter case, 404 for an unknown one. Probes now; when the service answers it is resumed with the services on its server and the response lists those resumed (none when it was not paused) and every service. 503 with the probe's error when it does not answer, and nothing changes.
- `GET /api/v1/services/outages?from&to`: per service, the pauses overlapping the period, the seconds paused inside it, the longest pause, and whether one is going on (the current pause counts up to now). The period follows the metrics endpoints: `to` defaults to now, `from` to a week before, at most 400 days.
- `GET /api/v1/lanes?limit=20`: every lane with its steps and capacity, the runs in it (project, document, step, status, entered), the number waiting, and the first `limit` waiting runs (at most 500) with their queue positions.

**Run and project views:**

- `RunQueue` (`@Repository`): the waiting runs are those with no slot whose `gata_claim_step` is a lane step, exactly the runs `admit` chooses from, in admission order (`created, id`). A run of a disabled project is in no queue. `annotate(RunStatus)`, `project(projectId)` and `lanes(limit)`.
- `RunStatus` gets `lane` (the lane the run is in or waits to enter), `queuePosition` (1 is the next to enter; null in the lane or when waiting for none) and `waitingFor` (the paused service its next step needs: the claim step, or the current step of a run a pause gave back). `IngestionService.runStatus` fills them, so `GET /runs/{runId}`, retrigger and release show them.
- `GET /projects/{projectId}/ingestion` adds `lanes` (each lane's capacity with the project's runs in it and waiting) and `pausedServices` (service, steps, paused since, next probe; no URL or error).

Tests: `ServiceControllerTest` (service names in any case, 404 for an unknown one). Against Postgres: a run in the lane reports it; a parsed run waits with claim step 300; queue positions follow admission order across projects; per-project counts in and waiting; the waiting list is limited and numbered over all waiting runs; a FAILED run leaves the queue; a run a pause gave back keeps its lane and reports its current step; outages cut a pause crossing the period start, list services without pauses with zeros, and count the current pause up to now; resume moves the pause to `gata_service_pauses` and a second resume finds nothing.

### Stage 5: docs

- `claude/step-outcomes.md`: `Paused` next to `Retry` and `Fail` in the outcome table, what pauses and what retries, and the pause limit.
- `claude/tenancy-readiness.md`: lane admission, paused services and `ModelServerLimiter` in the R6 capacity table; `gata_service_status` and `gata_service_pauses` as platform tables; lanes and pauses shared by decision; per-customer fairness in admission as part of what shared tenancy adds. `SchemaScopeTest.PLATFORM` lists both tables.
- `claude/dev-runbook.md`: section 7, *Lanes and paused services* (settings, the calls, what an upload burst and a stopped model server look like); MinerU `Unavailable` pauses parsing; the `Gave up after` causes; `Paused` in the section 14 table.
- `claude/metrics.md`: the `PAUSED` outcome as infrastructure, waiting time including lanes and pauses, and the outage report.
- `claude/key-management-plan.md`: `ServiceController` in the endpoint table.

## 5. Done when

- Ten PDFs uploaded together: MinerU parses them back to back without idle time between parses; only one run is ever in steps 300 to 600; the vLLM server never sees more than `max-concurrent-calls` requests, test endpoints included.
- `LLM_LANE_CAPACITY=2` puts two runs in the lane, and their calls share the server's permits.
- vLLM stopped during a batch: the run in the lane pauses, MinerU keeps parsing, no run fails, `/services` shows CHAT and VISION paused and `GET /runs/{runId}` shows `waitingFor`; vLLM started again, the run continues within one probe interval, or at once with `POST /services/chat/resume`.
- MinerU stopped: the lane keeps working through parsed documents; MinerU back, parsing continues.
- A failed document frees the lane for the next one.

## 6. Decisions

- **Migrations.** Decided: the schema stays consolidated in `V1_01` to `V1_10`. The lane columns and the service tables are in `V1_05`, and databases are reset (`GATA_DEV_RESET=true`) after each change. A separate migration is needed only once a database must keep its data.
- **Buffer limit.** Decided: none. MinerU parses every upload as soon as it can, so the next document is always ready when the lane frees. Checking parse settings before a large upload is done with the hold workflow (`holdAfterStep: 200` on a few samples). If a limit is ever needed, `gata.worker.lanes.<name>.max-waiting` would add steps 200 and 210 to the blocked steps while that many runs wait, counted with `RunQueue`'s waiting query.
