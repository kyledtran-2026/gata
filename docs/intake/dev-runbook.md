# GATA-Intake development runbook

Building and running GATA-Intake, resetting the development environment, then taking documents from upload to search with curl.

The curl commands are bash: Git Bash on Windows (installed with Git for Windows) or Ubuntu. They use `jq` to pick ids out of responses (`winget install jqlang.jq` on Windows, `sudo apt install jq` on Ubuntu). Without `jq`, drop the `| jq ...` part and copy ids from the JSON by hand.

The same operations, with tables instead of JSON and from PowerShell as well as bash, are commands of the `gata-in` tool (section 15).

## 0. Build and run

All commands run from the repository root: the application reads `deploy/.env` and `deploy/models` relative to its working directory (`claude/modules.md`).

```powershell
mvn test                                        # unit tests of gata-core and gata-intake
mvn test -pl gata-intake -am -Pintegration      # integration tests; needs Postgres, MinIO and the model servers
mvn -pl gata-intake -am spring-boot:run         # run from Maven
.\build.ps1                                     # jar plus image peaxy/gata-intake:<build>  (./build.sh on Ubuntu)
docker compose -f deploy/compose.yaml --profile app up -d   # the image as service peaxy-gata-intake
```

In IntelliJ, run `GataIntakeApplication` from module `gata-intake` with working directory `$PROJECT_DIR$`, and set the same working directory in the JUnit run configuration template.

## 1. Reset

The reset empties the MinIO bucket, drops every object in the database, and runs every Flyway migration again, so GATA starts as on a fresh install. A reset is for a clean slate, never for an upgrade:

- `V1_01` to `V1_10` are the baseline for an empty database. They create every object without `IF NOT EXISTS`, are never changed, and never run over an existing schema.
- `V1_11` onward change an existing schema. Each is written to run twice (`IF NOT EXISTS`, constraints dropped before they are added again), so a database with data upgrades by starting the new build.
- `R__views.sql` is repeatable: Flyway runs it again whenever it changes.

The reset runs only when all three hold:

| Setting | Where |
|---|---|
| `GATA_DEV_RESET=true` | `deploy/.env` |
| profile `dev` active | IntelliJ run configuration, **Active profiles: dev** (or `SPRING_PROFILES_ACTIVE=dev`; the `app` compose profile sets it) |
| `gata.objectstore.create-bucket=true` | `OBJECTSTORE_CREATE_BUCKET=true` in `deploy/.env` (the name `application.yaml` reads) |

1. Stop GATA.
2. In `deploy/.env` set `GATA_DEV_RESET=true`. Keep `GATA_DEV_API_ENABLED=true` for the cleanup endpoints in section 11.
3. Make sure Postgres, MinIO, MinerU and the model servers are up:
   ```bash
   docker compose -f deploy/compose.yaml --profile mineru up -d
   curl -s http://localhost:8000/v1/health          # MinerU reports 4.4.5
   ```
4. Start GATA once. The log shows, in this order:
   ```
   gata.dev.reset: deleted N objects from bucket gata; dropping every object in schema(s) public
   Successfully applied N migrations to schema "public", now at version v1.14
   Step catalog matches the Step enum: 13 steps, 100 (upload) to 1000 (completed)
   Coded values match their CHECK constraints: N enums, M columns
   Registered embedding space 1 (...) as ACTIVE: ... canaries
   Canary check REGISTER of embedding space 1 (...): passed
   Ingestion worker <host>-xxxxxxxx started; handlers for steps [...]
   ```
   If it stops with `gata.dev.reset empties bucket ... allowed only with gata.objectstore.create-bucket=true`, add `OBJECTSTORE_CREATE_BUCKET=true` to `deploy/.env` and start again.
5. **Set `GATA_DEV_RESET=false` right away.** Every start with `true` wipes everything again.

The first space registered on an empty database becomes ACTIVE by itself, so searches work as soon as documents reach step 700.

Step ids leave gaps and their hundreds digit is the phase: 100 upload, 200 MinerU parse, 205 text read again (PDF), 210 authored-file parse, 215 language check, 300 image descriptions, 310 table page re-reads, 320 table extraction, 400 chunking, 500 context lines, 600 questions, 700 embedding, 1000 completed. `gata_ingestion_steps` lists them, and `gata_map_ingestion_steps` gives each document type its steps and which of them are optional.

## 2. Shell setup

```bash
export GATA=http://localhost:8908
export GATA_API_KEY=change-me          # a platform key: one entry of GATA_API_KEYS in deploy/.env
H="X-API-Key: $GATA_API_KEY"
J="Content-Type: application/json"
```

The sections below use a platform key, which reaches everything. `gata-in keys new-api-key` makes a new one and prints the `sha256:` line for `GATA_API_KEYS`, so `deploy/.env` holds the key's hash rather than the key. A plain entry such as `change-me` also works, and the log warns about it at startup. Section 12 creates customer and project keys, which reach less.

## 3. Check the server

```bash
curl -s $GATA/actuator/health | jq .status                         # "UP"; needs no key
curl -s -H "$H" $GATA/api/v1/version | jq
curl -s -H "$H" $GATA/api/v1/embedding-spaces | jq '.[] | {id, name, status, configured, indexValid, passed: .lastCheck.passed}'
```

The embedding space should be `ACTIVE`, `configured: true`, `indexValid: true`, `passed: true`.

## 4. Customer and project

```bash
CUSTOMER_ID=$(curl -s -H "$H" -H "$J" -d '{"name":"Peterbilt Trucks","description":"Peterbilt Motors Company"}' \
  $GATA/api/v1/customers | jq -r .id)

PROJECT_ID=$(curl -s -H "$H" -H "$J" -d '{"name":"Service Manuals","description":"Peterbilt truck service manuals"}' \
  $GATA/api/v1/customers/$CUSTOMER_ID/projects | jq -r .id)

echo "customer $CUSTOMER_ID  project $PROJECT_ID"
```

The names must be unique: a second customer called `Peterbilt Trucks` answers 409. To find the ids again later:

```bash
curl -s -H "$H" "$GATA/api/v1/customers?name=Peterbilt%20Trucks" | jq '.[] | {id, name}'
curl -s -H "$H" $GATA/api/v1/customers/$CUSTOMER_ID/projects | jq '.[] | {id, name}'
```

## 5. Project ingestion settings (optional)

With no settings, step 400 picks the best-scoring extraction profile for each document, and runs go straight through to step 1000.

```bash
# Built-in extraction profiles
curl -s -H "$H" $GATA/api/v1/extraction-profiles | jq '.[] | {id, name, version, description}'

# Use one profile for every document in the project
curl -s -X PUT -H "$H" -H "$J" -d '{"holdAfterStep":null,"candidateProfileIds":["<profile-id>"]}' \
  $GATA/api/v1/projects/$PROJECT_ID/ingestion-settings | jq

# Or stop every run after parsing, to look at the parse before spending model calls.
# parse_authored (210) is the last parsing step: a PDF stops after parse_mineru, a Markdown or CSV file after parse_authored.
curl -s -X PUT -H "$H" -H "$J" -d '{"holdAfterStep":"parse_authored","candidateProfileIds":[]}' \
  $GATA/api/v1/projects/$PROJECT_ID/ingestion-settings | jq
```

With a hold, release the runs when ready (section 9).

To choose the extraction profiles from sample documents, start a learning session instead: it holds the uploads after parsing, proposes profiles per document family, and applies the ones accepted (`claude/extraction-learning.md`). While a session is open the project's mode is `LEARNING`, the session owns the hold, and a settings PUT that changes `holdAfterStep` answers 409.

A project has one language, English by default, and content in other languages is left out of its tables and chunks (`claude/chunk-quality.md`, *Project language*). Documents in two languages that must both be searched go into two projects. Set the language before uploading:

```bash
# Codes: en, fr, es, de, it, pt; any other answers 400
curl -s -X PUT -H "$H" -H "$J" -d '{"holdAfterStep":null,"candidateProfileIds":[],"language":"fr"}' \
  $GATA/api/v1/projects/$PROJECT_ID/ingestion-settings | jq '{language, holdAfterStep, profileSelection}'
```

The PUT replaces the hold and the candidates, so send their current values with it; a PUT without `language` keeps the language. It can be changed while a learning session is open. A run copies the language when it is created, so documents already ingested take a changed one when they are uploaded again with `?incrementRun=true`, or refreshed with `?fromStep=check_language`, which does not parse again. A refresh from step 400 is not enough: the tables read by steps 310 and 320 would still be those of the old language.

## 6. Upload

One file. Git Bash takes Windows paths with forward slashes:

```bash
curl -s -H "$H" -F "file=@C:/gata/docs/TM-9-1234.pdf" \
  $GATA/api/v1/projects/$PROJECT_ID/documents | tee /tmp/upload.json | jq
RUN_ID=$(jq -r .runId /tmp/upload.json)
```

| Status | `action` | Meaning |
|---|---|---|
| 201 | `CREATED`, `NEW_VERSION`, `NEW_RUN` | A run was created; the worker starts it within a few seconds |
| 200 | `EXISTING` | Same file as the latest version, whose run did not fail: nothing to do |
| 202 | `RETRIGGERED` | Same file, latest run FAILED: it continues from the failed step |
| 409 | `IN_PROGRESS` | Same file, its run is still going |

Add `?incrementRun=true` to process an unchanged file again as a new run.

A whole folder, one line per file:

```bash
for f in C:/gata/docs/*.{pdf,docx,pptx,html,md,txt,csv,xlsx}; do
  [ -e "$f" ] || continue
  curl -s -H "$H" -F "file=@$f" $GATA/api/v1/projects/$PROJECT_ID/documents \
    | jq -c --arg f "$(basename "$f")" '{file: $f, action, runId, step: .currentStep}'
done
```

Accepted types: pdf, png, jpg, jpeg, doc, docx, ppt, pptx, odt, odp, rtf, epub, html, htm (MinerU, step 200), and md, markdown, txt, csv, tsv, xlsx, xls (GATA, step 210).

`gata-in documents upload` (section 15) does the same for files, folders, patterns and lists of files, and finds or creates the customer and project first.

## 7. Status

```bash
# Counts by state, and per step what is running against its worker limit and what waits
curl -s -H "$H" "$GATA/api/v1/pipeline/summary?projectId=$PROJECT_ID" | jq

# Step attempts running now: item progress, time left, time since the last item, lease
curl -s -H "$H" "$GATA/api/v1/pipeline/active" \
  | jq '.[] | {document, step: "\(.step) \(.stepCode)", attempt, elapsedSeconds, items: "\(.itemsDone)/\(.itemsTotal)", remainingSeconds, sinceLastItemSeconds, leaseExpired}'

# Every run of the project, newest first
curl -s -H "$H" "$GATA/api/v1/pipeline/runs?projectId=$PROJECT_ID&latest=true" \
  | jq -r '.[] | [.state, "\(.step) \(.stepCode)", .document, .runId] | @tsv'

# Only runs that need attention
curl -s -H "$H" "$GATA/api/v1/pipeline/runs?state=FAILED&state=RETRY_WAIT&state=HELD" \
  | jq '.[] | {document, state, step, stepCode, error}'

# One run: its gata_run_status row and every step of its step list
curl -s -H "$H" $GATA/api/v1/pipeline/runs/$RUN_ID \
  | jq '{state: .run.state, step: "\(.run.step) \(.run.stepCode)", elapsed: .run.runElapsedSeconds, steps: [.steps[] | "\(.step) \(.stepCode) \(.phase) \(.totalSeconds // "-")s"]}'

# Its attempts, with errors and the details each step stored (MinerU tier, image counts, ...)
curl -s -H "$H" $GATA/api/v1/pipeline/runs/$RUN_ID/attempts \
  | jq '.[] | {step, stepCode, attempt, status, durationSeconds, error, details}'
```

What a run left out because it is not in the project's language, from step 400's details:

```bash
curl -s -H "$H" $GATA/api/v1/pipeline/runs/$RUN_ID/attempts \
  | jq '[.[] | select(.step == 400 and .status == "DONE")] | last | .details.language'
```

`dropped` counts texts, tables and letters per language, and `sections` names the first 20 sections left out. A document ingested before the project's language applied to it keeps its chunks until it is uploaded again with `?incrementRun=true`.

Refresh the summary and active attempts every 5 seconds:

```bash
while true; do clear
  curl -s -H "$H" "$GATA/api/v1/pipeline/summary?projectId=$PROJECT_ID" | jq -c '{total, states}'
  curl -s -H "$H" "$GATA/api/v1/pipeline/active" | jq -r '.[] | [.document, "\(.step) \(.stepCode)", "\(.elapsedSeconds)s", "\(.itemsDone // "-")/\(.itemsTotal // "-")"] | @tsv'
  sleep 5
done
```

`gata-in pipeline watch` shows the same as tables (section 15).

### Lanes and paused services

MinerU parses uploads one after another, and the model steps (300 to 600) work on one document at a time: a run enters the `llm` lane at its first model step and leaves it after step 600, so the next parsed document waits for the slot. Step 700 is outside the lane. When MinerU, a model server or the embedding server does not answer, that service is paused: its steps wait, every other step goes on, and the runs waiting use no attempts. A probe every 30 s, backing off to every 5 min, resumes it.

| Setting in `deploy/.env` | Default | Meaning |
|---|---|---|
| `LLM_LANE_CAPACITY` | 1 | Documents in the model steps at once |
| `CHAT_CONCURRENCY`, `VISION_CONCURRENCY` | 1 | Requests at once to the chat and vision server; one URL for both means one limit, and the two values must then be equal |
| `GATA_SERVICE_PROBE_INTERVAL`, `GATA_SERVICE_PROBE_MAX_INTERVAL` | 30s, 5m | First probe after a pause, and the longest wait between probes |

With more model capacity behind one URL (several vLLM servers behind nginx), raise `CHAT_CONCURRENCY` and `VISION_CONCURRENCY` to the total parallel slots and `LLM_LANE_CAPACITY` to the documents that should share them.

```bash
# A run: the lane it is in or waits for, its place in the queue (1 = next), the paused service it waits for
curl -s -H "$H" $GATA/api/v1/runs/$RUN_ID | jq '{currentStep, stepStatus, lane, queuePosition, waitingFor}'

# The project's runs in and waiting for each lane, and the paused services
curl -s -H "$H" $GATA/api/v1/projects/$PROJECT_ID/ingestion | jq '{lanes, pausedServices}'

# Platform keys: every lane with its runs and the first waiting ones
curl -s -H "$H" $GATA/api/v1/lanes \
  | jq '.[] | {lane, capacity, inLane: [.inLane[] | "\(.step) \(.document)"], waiting, next: [.next[] | "\(.position) \(.document)"]}'

# Platform keys: every service, its URLs, and when paused, since when, why, and the next probe
curl -s -H "$H" $GATA/api/v1/services | jq '.[] | {service, paused, pausedAt, nextProbeAt, probeFailures, lastError}'

# The server is back: resume now instead of waiting for the probe (503 with the reason if it still does not answer)
curl -s -X POST -H "$H" $GATA/api/v1/services/chat/resume | jq '{resumed}'

# How long each service was out over the last week
curl -s -H "$H" $GATA/api/v1/services/outages | jq -r '.services[] | [.service, .pauses, .pausedSeconds, .longestSeconds, .ongoing] | @tsv'
```

An upload of ten PDFs looks like this: `/pipeline/active` shows one run at 200; `/lanes` shows one run in `llm` and the parsed ones under `next`; `/runs/{runId}` of a parsed run shows `lane: "llm"` and its `queuePosition`. With the model server stopped, the log shows `CHAT paused` and `VISION paused` (one URL), `/services` shows both paused, the run in the lane waits at its step with `waitingFor: "CHAT"`, and MinerU keeps parsing. Started again, the run goes on within one probe interval, or at once after `POST /services/chat/resume`. In `/pipeline/runs` a waiting run is `RETRY_WAIT` until then, and its attempts show `PAUSED`.

### Disabling a customer or project

Disabling stops the keys and pauses ingestion without deleting anything; enabling continues every run from where it stopped. A customer needs a platform key, a project a customer `WRITE` key or a platform key.

```bash
curl -s -X POST -H "$H" -H "$J" -d '{"note":"Contract ended"}' $GATA/api/v1/projects/$PROJECT_ID/disable | jq '{state, disabledAt, disabledNote}'
curl -s -X POST -H "$H" $GATA/api/v1/projects/$PROJECT_ID/enable | jq '{state}'
# The same under /customers/$CUSTOMER_ID, for all of its projects

# Who disabled, enabled or deleted what, and why. With a platform key, /customers/events lists all customers, ?customerId= a deleted one
curl -s -H "$H" $GATA/api/v1/customers/$CUSTOMER_ID/events | jq -r '.[] | [.created, .event, (.project // "(customer)"), .actor, .remoteAddr, .note] | @tsv'

# Runs that wait for enabling
curl -s -H "$H" "$GATA/api/v1/pipeline/runs?state=DISABLED" | jq -r '.[] | [.project, .document, "\(.step) \(.stepCode)"] | @tsv'
```

The step running at that moment finishes, and its run gives up its lane slot at the next poll. Reads keep working; changes answer 409 `Project ... is disabled; enable it first`.

### Learning sessions and profile fit

```bash
# Mode, and the open session if any
curl -s -H "$H" $GATA/api/v1/projects/$PROJECT_ID/ingestion | jq '{mode, learningSessionId}'

# The project's sessions, newest first; one session's samples by state
curl -s -H "$H" $GATA/api/v1/projects/$PROJECT_ID/learning-sessions | jq -r '.[] | [.id, .status, .method, .created] | @tsv'
curl -s -H "$H" $GATA/api/v1/learning-sessions/$SESSION_ID | jq '{status: .session.status, error: .session.error, counts}'

# How well the project's profiles fit its documents, and whether a session is suggested
curl -s -H "$H" $GATA/api/v1/projects/$PROJECT_ID/extraction-fit | jq '{learningSuggested, reason, profiles: [.profiles[] | {name, version, documents, meanScore, weak}]}'
```

`v_gata_learning_sessions` gives the same counts per session in SQL. An analysis runs as a background job (`LEARNING_JOB_ENABLED`): a session in `ANALYZING` is claimed by one instance with a lease, and a session whose analysis failed is back in `COLLECTING` with `error` set. The rest is in `claude/extraction-learning.md`.

A run is finished when its state is `COMPLETED` or `COMPLETED_WITH_GAPS` (step 1000). Searches find a document once its run is completed: that run becomes the document's active run. `COMPLETED_WITH_GAPS` means an optional step left items failed (PARTIAL) or could not run (SKIPPED); section 14 says how to read and fill the gaps.

## 8. Search

Build the body with `jq -n`, so the question needs no JSON escaping:

```bash
search() {   # search "question" [MODE] [k]
  jq -n --arg q "$1" --arg p "$PROJECT_ID" --arg m "${2:-HYBRID}" --argjson k "${3:-5}" \
     '{query: $q, projectIds: [$p], mode: $m, k: $k}' \
  | curl -s -H "$H" -H "$J" -d @- $GATA/api/v1/search \
  | jq '{mode, took: .tookMs, space: .space.name, codes, hits: [.hits[] | {rank, score, document, sectionPath, pages: (.pageLabels | join(",")), matchedQuestion, text: .text[0:300]}]}'
}

search "What torque for the reservoir mounting bolts?"
search "What torque for the reservoir mounting bolts?" KEYWORD
search "What torque for the reservoir mounting bolts?" VECTOR 10
search "part number 7552214" KEYWORD
```

| Field | Meaning |
|---|---|
| `mode` | `HYBRID` (vectors and keywords fused; the default for real use), `VECTOR`, or `KEYWORD` |
| `k` | Results, 1 to 100; default 10 |
| `questionWeight` | Weight of the generated questions, 0 to 1; 0 searches content only. Default 0.9 |
| `maxQuestions` | Search only questions numbered up to this (1 to 20), to see what fewer questions per chunk would find |
| `projectIds` | One or more projects; required |

Each hit shows `contentRank`, `questionRank` and `keywordRank` (0 when absent from that list), and `matchedQuestion` when a generated question brought it in.

## 9. When something goes wrong

```bash
# FAILED run: continue from the failed step
curl -s -X POST -H "$H" $GATA/api/v1/runs/$RUN_ID/retrigger | jq '{currentStep, stepStatus}'

# Finished run: run again from a step. FAILED redoes only failed or missing model results,
# STALE those from another model or prompt version, ALL every one.
curl -s -X POST -H "$H" "$GATA/api/v1/runs/$RUN_ID/refresh?fromStep=320&mode=FAILED" | jq '{currentStep, stepStatus}'

# The same for every document of the project
curl -s -X POST -H "$H" "$GATA/api/v1/projects/$PROJECT_ID/refresh?fromStep=600&mode=STALE" | jq

# Only the runs with a gap at step 600 (PARTIAL or SKIPPED), redoing only what is still failed
curl -s -X POST -H "$H" "$GATA/api/v1/projects/$PROJECT_ID/refresh?fromStep=600&mode=FAILED&onlyGaps=true" \
  | jq '{requested: [.requested[].document], skipped: [.skipped[] | {document, reason}]}'

# HELD runs: release one, or the whole project (which also removes the project's hold)
curl -s -X POST -H "$H" $GATA/api/v1/runs/$RUN_ID/release | jq '{currentStep, stepStatus}'
curl -s -X POST -H "$H" $GATA/api/v1/projects/$PROJECT_ID/ingestion/release | jq
```

To find out why a run failed before retriggering it, see section 13; for gaps and failed model calls, section 14.

## 10. Evaluate retrieval

Put the project id in the question set's `projects:` list, then post it:

```bash
sed "s/00000000-0000-0000-0000-000000000000/$PROJECT_ID/" gata-intake/src/test/resources/retrieval-eval/authored.yaml > /tmp/eval.yaml
curl -s -H "$H" -H "Content-Type: application/yaml" --data-binary @/tmp/eval.yaml \
  $GATA/api/v1/search/evaluate > /tmp/eval-report.json
jq '.summary[] | {setting: .setting.name, scores}' /tmp/eval-report.json   # one line per mode and weight
jq '.groups' /tmp/eval-report.json                                          # the same per group (md, txt, sheet)
jq '.questions[] | {id, firstRelevant}' /tmp/eval-report.json               # rank of the first relevant hit, 0 = missed
```

`gata-in search evaluate --set /tmp/eval.yaml` does the same and saves the report as `<date>-<name>.json` with a Markdown summary of the grid.

### Test sets from stored questions

Step 600's questions can be read back as evaluation sets: a reproducible sample of a project, or every question of a document in pages (`claude/questions.md`, *Reading stored questions*).

```bash
# 50 questions, one per chunk, the same every time with seed 42; posted unchanged
curl -s -H "$H" "$GATA/api/v1/projects/$PROJECT_ID/questions/sample?n=50&seed=42&kinds=TEXT,TABLE_DESCRIPTION&format=evaluation" > /tmp/sample.yaml
curl -s -H "$H" -H "Content-Type: application/yaml" --data-binary @/tmp/sample.yaml $GATA/api/v1/search/evaluate \
  | jq '.summary[] | {setting: .setting.name, scores}'

# A document: what its active run holds, then its questions 500 at a time
curl -s -H "$H" $GATA/api/v1/documents/$DOCUMENT_ID/questions/summary | jq '{runId, chunks, questions, failedSets, models}'
curl -s -H "$H" "$GATA/api/v1/documents/$DOCUMENT_ID/questions?limit=500" | jq '{runId, n: (.questions | length), next}'
curl -s -H "$H" "$GATA/api/v1/documents/$DOCUMENT_ID/questions?limit=500&after=<next>" | jq '{n: (.questions | length), next}'
```

The sets carry `excludeOwnQuestion: true`, so a question cannot find its own stored vector. Their scores are an upper bound, since the questions reuse their chunk's wording: compare settings with them, and judge search with hand-written sets.

### Extraction profile benchmark

`BenchmarkRunner` (test scope) prints how each profile structures a set of parsed documents: score, both outline agreements, sections, the build time, and, for documents with a hand-written reference outline, heading precision and recall of the top two levels. It is what tells whether the score and the agreement rank profiles the way a person would, so run it after changing a built-in profile, the score, or the learning generators.

```powershell
mvn -pl gata-intake test-compile exec:java -Dexec.classpathScope=test `
  -Dexec.mainClass=net.peaxy.gata.intake.learning.extraction.BenchmarkRunner -Dexec.args=claude/learning-benchmark
```

The folder holds, per document, `<name>.json` (MinerU 4's `structured_content.json`, renamed after the document) or `<name>_content_list_v2.json`, an optional `<name>.outline.yaml` reference outline (a list of `{number, title, depth}` for depths 1 and 2), and optional extra profiles in `profiles/*.yaml`, run after the built-in ones. A run's `structured_content.json` is under its `mineru/` prefix in the bucket. In IntelliJ, run `BenchmarkRunner` with the folder as its program argument and the repository root as working directory.

## 11. Clean up without a full reset (development API)

Needs `GATA_DEV_API_ENABLED=true`.

```bash
curl -s -X DELETE -H "$H" $GATA/api/v1/dev/projects/$PROJECT_ID | jq      # project, documents, runs, objects
curl -s -X DELETE -H "$H" $GATA/api/v1/dev/customers/$CUSTOMER_ID | jq    # customer and everything below it
curl -s -H "$H" $GATA/api/v1/dev/orphan-objects | jq                      # bucket folders no project owns
```

Both deletes answer 409 while a run of theirs is in progress.

## 12. Customer and project keys

A customer key reaches every project of its customer; a project key reaches one project. Each is `READ` or `WRITE`, expires, and is shown only once, in the answer that creates it. Only a platform key or a customer `WRITE` key of the same customer creates keys, and a key never creates one with a higher level or a later expiry than its own. The rules are in `claude/key-management-plan.md`.

Which key is this?

```bash
curl -s -H "$H" $GATA/api/v1/whoami | jq          # scope PLATFORM, keyRef config[0]
```

A customer key, for a tool that manages the customer's projects. Without `expiresAt` it expires after `GATA_KEYS_DEFAULT_LIFETIME` (90 days):

```bash
jq -n '{title: "Peterbilt automation", ownerContact: "ops@peterbilt.example", scope: "CUSTOMER", level: "WRITE"}' \
  | curl -s -H "$H" -H "$J" -d @- $GATA/api/v1/customers/$CUSTOMER_ID/api-keys | tee /tmp/customer-key.json \
  | jq '.apiKey | {id, keyPrefix, scope, level, expiresAt}'
CUSTOMER_KEY=$(jq -r .key /tmp/customer-key.json)
```

The key (`gak_...`) is in `.key` and nowhere else: put it in the tool's secret store, then delete `/tmp/customer-key.json`.

A read-only project key for a dashboard, made with the customer key and expiring in 30 days:

```bash
jq -n --arg p "$PROJECT_ID" --arg e "$(date -u -d '+30 days' +%FT%TZ)" \
   '{title: "Manuals dashboard", ownerContact: "ops@peterbilt.example", scope: "PROJECT", projectId: $p,
     level: "READ", expiresAt: $e}' \
  | curl -s -H "X-API-Key: $CUSTOMER_KEY" -H "$J" -d @- $GATA/api/v1/customers/$CUSTOMER_ID/api-keys \
  | tee /tmp/project-key.json | jq '.apiKey | {id, scope, level, projectId, expiresAt}'
PROJECT_KEY=$(jq -r .key /tmp/project-key.json)
```

To limit a key to client addresses, add `"allowedCidrs": ["10.0.0.0/8"]`. From any other address it gets 401, and the refusal is in its events.

What the project key may do:

```bash
P="X-API-Key: $PROJECT_KEY"
curl -s -H "$P" $GATA/api/v1/whoami | jq '{scope, level, projectId, expiresAt, expiresSoon}'
curl -s -o /dev/null -w '%{http_code}\n' -H "$P" $GATA/api/v1/projects/$PROJECT_ID                            # 200
curl -s -o /dev/null -w '%{http_code}\n' -H "$P" -X PUT -H "$J" -d '{}' $GATA/api/v1/projects/$PROJECT_ID     # 403: READ key
curl -s -o /dev/null -w '%{http_code}\n' -H "$P" $GATA/api/v1/customers/$CUSTOMER_ID/api-keys                 # 403: needs a customer key
curl -s -o /dev/null -w '%{http_code}\n' -H "$P" $GATA/api/v1/projects/00000000-0000-0000-0000-000000000000   # 404
```

| Status | Meaning |
|---|---|
| 401 | No key, or an unknown, revoked, expired or wrong-address key, or one whose customer or project is disabled. The answer is the same for all of them; the key's events say which |
| 403 | The key reaches the resource but may not do this: a `READ` key on a change, a project key on a customer operation, a stored key on a platform endpoint |
| 404 | The resource does not exist, or belongs to another customer or project. The two answer the same |

A response carries `Gata-Key-Expires` once its key expires within 14 days (`gata.security.keys.expiry-warning`).

The customer's keys, and those about to expire:

```bash
curl -s -H "$H" "$GATA/api/v1/customers/$CUSTOMER_ID/api-keys?state=ACTIVE" \
  | jq -r '.[] | [.id, .keyPrefix, .scope, .level, .title, .expiresAt, (.lastUsedAt // "never")] | @tsv'
curl -s -H "$H" "$GATA/api/v1/customers/$CUSTOMER_ID/api-keys?expiringWithin=P14D" | jq '.[] | {title, ownerContact, expiresAt}'
```

Revoke a key. Its next request gets 401:

```bash
KEY_ID=$(jq -r .apiKey.id /tmp/project-key.json)
curl -s -H "$H" -H "$J" -d '{"reason": "COMPROMISED", "note": "pasted in a ticket"}' \
  $GATA/api/v1/customers/$CUSTOMER_ID/api-keys/$KEY_ID/revoke | jq '{state, revokedAt, revokedBy}'
curl -s -o /dev/null -w '%{http_code}\n' -H "$P" $GATA/api/v1/whoami                                          # 401
curl -s -H "$H" $GATA/api/v1/customers/$CUSTOMER_ID/api-keys/$KEY_ID/events | jq '.[] | {event, actor, remoteAddr, details, created}'
```

The events show when the key was created and by which key, every change, the revocation, and refused attempts with the revoked key afterwards (at most one per minute per kind).

To rotate a key without a gap, create its replacement with `"replacesKeyId": "<old key id>"`, move the tool to the new key, then revoke the old one with `"reason": "ROTATED"`. Title, description, owner contact and address list can be changed with `PUT .../api-keys/{keyId}`; scope, level, project and expiry cannot, so a key with other rights is a new key.

The configured platform keys, by position, with the first characters of their hash and their last use:

```bash
curl -s -H "$H" $GATA/api/v1/platform-keys | jq
```

They change only in `deploy/.env`. To rotate one: add the new `sha256:` entry next to the old one, restart, move the operators and scripts to the new key, remove the old entry, restart again.

## 13. Debugging and known errors

### Reading a run's error

The pipeline endpoints read the `gata_run_status` view, which is `gata_ingestion_runs` joined with its document, project and step names, so a failed run's error needs no SQL:

| Instead of | Call |
|---|---|
| `select * from gata_ingestion_runs` | `GET /api/v1/pipeline/runs` (newest first; filter with `state`, `projectId`, `documentId`; page with `before`) |
| `... where step_status = 'FAILED'` | `GET /api/v1/pipeline/runs?state=FAILED` |
| `... where id = '<run>'` | `GET /api/v1/pipeline/runs/{runId}` |
| `select * from gata_ingestion_step_log where run_id = '<run>'` | `GET /api/v1/pipeline/runs/{runId}/attempts` |

```bash
# Every run that needs attention, with its error
curl -s -H "$H" "$GATA/api/v1/pipeline/runs?state=FAILED&state=RETRY_WAIT" \
  | jq '.[] | {runId, document, state, step: "\(.step) \(.stepCode)", attempts, retryInSeconds, error}'

# One run's attempts: each try of each step, with its own error and details
curl -s -H "$H" $GATA/api/v1/pipeline/runs/$RUN_ID/attempts \
  | jq '.[] | {step, stepCode, attempt, status, durationSeconds, error, details}'
```

`error` on the run is the last error; the attempts show every one. The MinerU task id and instance (`mineru_task_id`, `mineru_instance`) are only in `gata_ingestion_runs`.

A key sees only the runs of its own customer or project, so a run missing from these answers with a customer or project key may belong to another one; a platform key sees every run.

### How MinerU failures end a run

Step 200 maps every MinerU failure to one of four kinds (`MineruException`), and the kind decides whether the worker tries again:

| Kind | Cause | What the worker does |
|---|---|---|
| `Unavailable` | Connection error, timeout, HTTP 5xx or 429, no healthy instance | Pauses MinerU (section 7, *Lanes and paused services*): no run parses until `/v1/health` answers again, and the waiting runs use no attempts |
| `TaskLost` | MinerU no longer knows the task (restart, expiry) or it passed `gata.mineru.task-timeout` | Submits the document again |
| `TaskFailed` | MinerU reports that the parse failed | FAILED at once: trying the same document again gives the same answer until the cause is fixed |
| `Protocol` | Unexpected response, usually a version or configuration mismatch | FAILED at once |

After fixing the cause, continue the run from step 200 with `POST /api/v1/runs/{runId}/retrigger` (section 9).

### `No healthy MinerU instance among [http://...]`

```
MINERU paused: no step that needs it (steps [200]) runs until it answers again; probing in 30.0 s. No healthy MinerU instance among [http://mineru-api-gata:8002]
```

Before each submission GATA calls `GET /v1/health` on every URL in `GATA_MINERU_INSTANCES`, allowing `gata.mineru.health-timeout` (3 s), and counts an instance only if it answers 200. None did, so the step ended as `Unavailable` and MinerU was paused: parsing waits, and `GET /api/v1/services` shows the error and the next probe. The probe asks the same health endpoint, so once the fix below is in, parsing goes on by itself.

The GATA log names the reason for each instance as `MinerU service at <url> is not reachable: <exception>`; no such line means MinerU answered, but not with 200.

| Exception in the log | Cause | Fix |
|---|---|---|
| `UnknownHostException`, `UnresolvedAddressException` | GATA runs on the host (IntelliJ, `java -jar`) and the URL uses the compose service name, which only containers on the compose network resolve | `GATA_MINERU_INSTANCES=http://localhost:${MINERU_PORT}` in `deploy/.env` |
| `ConnectException` | Nothing listens at that host and port: MinerU is down, or the URL uses the wrong port | See the port rule below |
| `HttpTimeoutException` | MinerU is up but slow to answer: the GPU is busy, or the server is still loading models (about three minutes at `standard`) | Wait; if it recurs, raise `gata.mineru.health-timeout` |

The port in the URL depends on where GATA runs. `MINERU_PORT` is only the host side of the mapping `"${MINERU_PORT}:8000"`; the server inside the container always listens on 8000, and container-to-container traffic never passes through the mapping:

| GATA runs in | `GATA_MINERU_INSTANCES` |
|---|---|
| The `peaxy-gata-intake` container | `http://mineru-api-gata:8000`, whatever `MINERU_PORT` is |
| IntelliJ or `java -jar` on the host | `http://localhost:${MINERU_PORT}` |
| Another machine | `http://<gpu-host>:${MINERU_PORT}` |

Check from the same place GATA runs:

```bash
docker ps --filter name=mineru-api-gata --format '{{.Names}}  {{.Status}}'      # Up ... (healthy)
curl -si http://localhost:${MINERU_PORT:-8000}/v1/health                         # from the host
docker exec gata-intake curl -si http://mineru-api-gata:8000/v1/health           # from the app container
curl -s $GATA/actuator/health | jq '.components'                                  # what GATA itself sees
```

### `parse_failed: Engine core initialization failed`

```
MinerU could not parse the document (task job_...): parse_failed: Engine core initialization failed. See root cause above. Failed core proc(s): {}
```

GATA reached MinerU and the task was accepted, but MinerU failed inside. At `standard` the API server starts its own vLLM engine for the 1.2B VLM when the first PDF or image needs it, and that engine did not start. MinerU reports this as a failed parse, so the step ends as `TaskFailed` without retries.

The cause is in MinerU's log, above the line GATA reports:

```bash
docker logs mineru-api-gata 2>&1 | grep -n -B60 "Engine core initialization failed" | less
nvidia-smi                                   # on the host: what else holds GPU memory
docker exec mineru-api-gata nvidia-smi       # the container sees the GPU
```

| Root cause in the MinerU log | Meaning | Fix |
|---|---|---|
| `Free memory on device ... is less than desired GPU memory utilization`, `No available memory for the cache blocks`, `CUDA out of memory` | Not enough free VRAM: the engine asks for about 6 GB plus the small models, and another model server on the same GPU already holds it | Give MinerU its share of the GPU (stop or shrink the other server), or run MinerU on another GPU |
| `No CUDA GPUs are available`, `Found no NVIDIA driver`, `nvidia-smi` fails in the container | The container does not see the GPU | NVIDIA Container Toolkit (Linux) or WSL2 GPU support (Docker Desktop), then recreate the container |
| `CUDA driver version is insufficient` | Host driver older than the image's CUDA | Update the host NVIDIA driver |
| Compute capability, FlashInfer or kernel errors | GPU too old for the image's vLLM build | A newer GPU, or the `basic` tier |

To confirm that vLLM is the problem rather than the document, set `MINERU_TIER=basic` in `deploy/.env` (small models only, no VLM), run `docker compose -f deploy/compose.yaml --profile mineru up -d`, and retrigger. A run that parses at `basic` has a GPU problem at `standard`. `basic` reads complex layouts less well, so return to `standard` once the GPU is fixed.

### Startup stops: step catalog or coded values

```
The step catalog (gata_ingestion_steps) does not match the Step enum:
  - step 310 is 'table_pages' in the catalog and 'reread_table_pages' in the enum
```

```
CHECK constraints and catalogued enums disagree:
  - gata_learning_samples.excluded_reason: enum sampleExclusion has TOO_LARGE, which the CHECK does not allow
```

GATA compares the database with its enums after Flyway and before the worker starts (`claude/enums.md`, section 4), and stops when they differ, because every step id or coded value read from such a database would mean something else to this build. Each line names the step or the column and the values on each side.

| Cause | Fix |
|---|---|
| The database was migrated by another build (an older checkout, a branch) | Start the build that matches it, or reset a development database (section 1) |
| An enum constant was added or removed without a migration changing the column's `CHECK` | Add the migration (`claude/enums.md`, section 2) |
| A migration changed a `CHECK` without the enum | Change the enum in the same commit |
| `... but no catalogued enum names this column` | A new coded column without its enum: add the enum with `@Catalogued(columns = "table.column")` |

`The enum catalog has N problems` before either message is a mistake in the enums themselves (two constants with one code, an empty label, a name used twice); the lines name the class and constant.

### `Document is fr, project is en`

Step `check_language` (215) found text in another language and none in the project's, so the run is FAILED before any model step. A run whose step list has no step 215 fails at step 400 with the same message. A retrigger gives the same answer, because the run keeps its language. Upload the document to a project of its language.

If the project's language was wrong, set it (section 5) and refresh the run from the check:

```bash
curl -s -X POST -H "$H" "$GATA/api/v1/runs/$RUN_ID/refresh?fromStep=check_language" | jq '{currentStep, stepStatus}'
```

If the document is in the project's language after all, the detector was wrong about nearly all of its text: look at what MinerU or step 205 made of it (`GET /api/v1/documents/{documentId}/text-layer-check`), because text broken into single letters no longer reads as any language.

### `Gave up after N attempts over <time>: ...`

The step hit a server or environment problem on every attempt (`StepResult.Retry`): `gata.llm.items.max-consecutive-timeouts` items in a row timing out, an object store error, or a service paused `gata.worker.services.max-pauses-per-step` times (10) at this step because it answers its probe but fails this document's requests. A server that does not answer at all does not end here: it is paused (section 7). `N` is `gata.worker.max-attempts`; the time runs from the first attempt's start to now, backoff waits included, so it says how long the run was kept trying. The rest of the message is the last attempt's reason and names the item it stopped on (`chunk 42 "3.2 Hydraulic reservoir" [<chunk id>]: ...`). Optional steps fail the run this way too: a server problem is not the document's. Fix the server, then retrigger.

A run whose worker kept dying mid-step fails with `Step N did not finish after M attempts over <time>` instead; its attempts show as `LEASE_LOST`.

## 14. Step results, failed model calls, and gaps

### Required and optional steps

Each document type marks some of its steps optional (`gata_map_ingestion_steps.optional_steps`): for a PDF, image descriptions (300), table page re-reads (310), table descriptions (320), context lines (500) and questions (600). Parsing, the language check, chunking and embedding are always required. What a step's outcome does to the run:

| Step returns | Required step | Optional step |
|---|---|---|
| Done, every item OK | DONE, run goes on | DONE, run goes on |
| Done, some items failed | PARTIAL, run goes on | PARTIAL, run goes on |
| A service that does not answer (Paused) | the service paused, the run waits without using the attempt | the same |
| A server problem (Retry) | tried again, then the run FAILED | the same |
| A problem of this document (Fail) | the run FAILED | SKIPPED, run goes on |

One item timing out is that item's failure; `gata.llm.items.max-consecutive-timeouts` (default 3) in a row is a server problem.

### Reading where a run stands

```bash
# Completeness and every step's result: counts, coverage, the first error of a PARTIAL step
curl -s -H "$H" $GATA/api/v1/runs/$RUN_ID \
  | jq '{completeness, results: [.results[] | {step, stepCode, status, itemsTotal, itemsOk, itemsFailed, itemsSkipped, coverage, error}]}'

# Runs with gaps, and which steps
curl -s -H "$H" "$GATA/api/v1/pipeline/runs?state=COMPLETED_WITH_GAPS&projectId=$PROJECT_ID" \
  | jq -r '.[] | [.document, (.gapSteps | map(tostring) | join(",")), .runId] | @tsv'

# Coverage per step over the project's runs of the last 7 days
curl -s -H "$H" "$GATA/api/v1/metrics/coverage?projectId=$PROJECT_ID" \
  | jq -r '.steps[] | [.step, .stepCode, .done, .partial, .skipped, .failed, .avgCoverage, .belowFull] | @tsv'
```

Coverage is items OK of the items the step meant to process: chunks too short for questions or images too small to describe are skipped on purpose, not gaps. `GET /api/v1/pipeline/runs/{runId}` shows the same result per step beside its timing.

### Failed model calls

Every call that failed for an item is kept, with the request exactly as sent and what came back, until the item succeeds:

```bash
# The run's failed calls, without request and response
curl -s -H "$H" "$GATA/api/v1/runs/$RUN_ID/llm-failures?step=600" \
  | jq -r '.[] | [.callNo, .kind, .model, .itemLabel, .error[0:80]] | @tsv'

# One in full, and its request ready to send to any OpenAI-compatible server
FAILURE_ID=$(curl -s -H "$H" "$GATA/api/v1/runs/$RUN_ID/llm-failures?step=600" | jq -r '.[0].id')
curl -s -H "$H" $GATA/api/v1/runs/$RUN_ID/llm-failures/$FAILURE_ID \
  | jq '{kind: .failure.kind, error: .failure.error, finishReason: .response.finishReason, tokens: .response.completionTokens}'
curl -s -H "$H" "$GATA/api/v1/runs/$RUN_ID/llm-failures/$FAILURE_ID/request?model=qwen3-14b" > /tmp/request.json
curl -s -H "$J" -d @/tmp/request.json http://localhost:8080/v1/chat/completions | jq '.choices[0].finish_reason'

# Across the project: what fails most, by step, kind and model
curl -s -H "$H" "$GATA/api/v1/metrics/model-failures?projectId=$PROJECT_ID" \
  | jq -r '.groups[] | [.step, .kind, .model, .calls, .items] | @tsv'
```

| Kind | Meaning | Usual fix |
|---|---|---|
| `TRUNCATED` | Cut off at max_tokens, also after the retry with another seed: a repetition loop or a limit too low | Another model or quantization, or a higher max-tokens for the step |
| `INVALID_JSON` | The answer does not parse as the response schema | A server that enforces `response_format`, or another model |
| `NO_USABLE_ANSWER` | Valid JSON the step could not use (no question, no rows) | Look at the response; often the prompt or the item |
| `REJECTED` | A 4xx, or an empty answer | The request: context too long, image too large, model name |
| `TIMED_OUT` | GATA's request timeout or a gateway's 504 | Raise the gateway's or GATA's timeout above what the items need |

`gata-in llm replay` sends a project's or run's failed requests to another server or model and prints, per failure, the original kind against what the target returned, to try a model on exactly the items that failed before switching to it. The requests go out byte for byte as GATA recorded them, and the target never receives the GATA key.

### Filling gaps

Once the cause is fixed, refresh only the runs with a gap at the step, in FAILED mode: only the items still failed get model calls, and the later steps rebuild what those change (chunks with new descriptions, vectors of changed chunks and new questions).

```powershell
gata-in pipeline fill-gaps --project "Peterbilt Trucks/Service Manuals" --step 600 --wait
```

It calls `POST /projects/{projectId}/refresh?fromStep=600&mode=FAILED&onlyGaps=true` (section 9) and, with `--wait`, prints each run's new completeness and result for the step. A run keeps its data searchable while the refresh runs. Fill from the earliest step with gaps first: a refresh from 320 runs 600 again for the same runs.

## 15. The gata-in tool

`gata-in` runs the operations of sections 6 to 14 from PowerShell or bash, and prints tables instead of JSON. It needs Python 3.11 or later and nothing else.

```powershell
py scripts\gata-in.py --help                  # python3 scripts/gata-in.py on Ubuntu
pipx install -e scripts\gata-in               # optional: puts gata-in on the PATH; -e runs the checkout's code
```

**Settings.** Copy `scripts/gata-in/gata-in.example.toml` to `scripts/gata-in.toml`, which git ignores, and set the `local` profile's key. A flag (`--base-url`, `--api-key`, `--profile`) beats an environment variable (`GATA_BASE_URL`, `GATA_API_KEY`, `GATA_PROFILE`), which beats the profile, which beats the defaults (`http://localhost:8908`, no key). `GATA_IN_CONFIG` names another file; without `scripts/gata-in.toml` the tool reads `%APPDATA%\gata\gata-in.toml` on Windows or `~/.config/gata/gata-in.toml` elsewhere.

```powershell
gata-in config show --check                   # each setting and where it comes from; one call confirms URL and key
```

**Menu.** `gata-in` alone, or `gata-in <area>`, opens a menu in a terminal: an area, an action, then a prompt per option, with the projects and runs on the server listed to pick from. Before it runs a command it prints the command line, without the key, so what the menu did can be pasted into a script. `q` goes back, Ctrl-C cancels.

**Commands.** A project is given as its id or as `Customer/Project` by name.

```powershell
gata-in documents upload --customer "Peterbilt Trucks" --project "Service Manuals" --files "C:/gata/docs/*.pdf"
gata-in documents upload --set peterbilt --dry-run          # an [uploads.peterbilt] set in the config file
gata-in pipeline watch --project "Peterbilt Trucks/Service Manuals"
gata-in runs status <run-id>
gata-in runs retrigger <run-id> --wait
gata-in runs refresh <run-id> --from-step 320 --mode FAILED --wait
gata-in pipeline fill-gaps --project "Peterbilt Trucks/Service Manuals" --step 600 --wait
gata-in questions preview --project "Peterbilt Trucks/Service Manuals" --per-kind 6 --out question-review.md
gata-in questions sample --project "Peterbilt Trucks/Service Manuals" --n 100 --seed 42      # sample-service-manuals-s42.yaml
gata-in questions export --document <document-id>                     # every question, one evaluation set per 1,000
gata-in search evaluate --set eval.yaml --out-dir evaluations
gata-in llm replay --project "Peterbilt Trucks/Service Manuals" --kind TRUNCATED --server http://localhost:8080/v1 --model qwen3-14b
gata-in keys new-api-key
gata-in keys new-release-key --name release-signing-2027
```

Each command's `--help` lists its options. Exit codes: 0 success, 1 a refused or failed request or run, 2 a usage or settings error, 130 interrupted. `--wait` prints a line when a run's step changes, keeps waiting through a GATA restart until `--timeout-minutes`, and Ctrl-C stops only the waiting: the requested runs go on.

The tool's tests run from `scripts/gata-in` with `py -m unittest`, against a fake GATA-IN in the test process.
