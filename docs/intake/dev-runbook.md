# GATA-Intake development runbook

Building and running GATA-Intake, resetting the development environment, then taking documents from upload to search with curl.

The curl commands are bash: Git Bash on Windows (installed with Git for Windows) or Ubuntu. They use `jq` to pick ids out of responses (`winget install jqlang.jq` on Windows, `sudo apt install jq` on Ubuntu). Without `jq`, drop the `| jq ...` part and copy ids from the JSON by hand.

## 0. Build and run

All commands run from the repository root: the application reads `deploy/.env` and `deploy/models` relative to its working directory ([modules.md](../modules.md)).

```powershell
mvn test                                        # unit tests of gata-core and gata-intake
mvn test -pl gata-intake -am -Pintegration      # integration tests; needs Postgres, MinIO and the model servers
mvn -pl gata-intake -am spring-boot:run         # run from Maven
.\build.ps1                                     # jar plus image peaxy/gata-intake:<build>  (./build.sh on Ubuntu)
.\build-chat.ps1                                # the same for GATA-CHAT: image peaxy/gata-chat-onprem:<build>
docker compose -f deploy/compose.yaml --profile app up -d   # both images, as services peaxy-gata-intake and peaxy-gata-chat
docker compose -f deploy/compose.yaml --profile app up -d peaxy-gata-chat   # only GATA-CHAT
```

In IntelliJ, run `GataIntakeApplication` from module `gata-intake` with working directory `$PROJECT_DIR$`, and set the same working directory in the JUnit run configuration template.

## 1. Reset

The reset empties the MinIO bucket, drops every object in the database, and runs the Flyway migrations again (V1_01 to V1_28), so GATA starts as on a fresh install. It runs only when all three hold:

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
   Successfully applied N migrations to schema "public", now at version v1.28
   Registered embedding space 1 (...) as ACTIVE: ... canaries
   Canary check REGISTER of embedding space 1 (...): passed
   Ingestion worker <host>-xxxxxxxx started; handlers for steps [...]
   ```
   If it stops with `gata.dev.reset empties bucket ... allowed only with gata.objectstore.create-bucket=true`, add `OBJECTSTORE_CREATE_BUCKET=true` to `deploy/.env` and start again.
5. **Set `GATA_DEV_RESET=false` right away.** Every start with `true` wipes everything again.

The first space registered on an empty database becomes ACTIVE by itself, so searches work as soon as documents reach step 70.

## 2. Shell setup

```bash
export GATA=http://localhost:8908
export GATA_API_KEY=change-me          # a platform key: one entry of GATA_API_KEYS in deploy/.env
H="X-API-Key: $GATA_API_KEY"
J="Content-Type: application/json"
```

The sections below use a platform key, which reaches everything. `scripts/new-api-key.ps1` makes a new one and prints the `sha256:` line for `GATA_API_KEYS`, so `deploy/.env` holds the key's hash rather than the key. A plain entry such as `change-me` also works, and the log warns about it at startup. Section 12 creates customer and project keys, which reach less.

## 3. Check the server

```bash
curl -s $GATA/actuator/health | jq .status                         # "UP"; needs no key
curl -s -H "$H" $GATA/api/v1/version | jq
curl -s -H "$H" $GATA/api/v1/embedding-spaces | jq '.[] | {id, name, status, configured, indexValid, passed: .lastCheck.passed}'
```

The embedding space should be `ACTIVE`, `configured: true`, `indexValid: true`, `passed: true`.

## 4. Customer and project

```bash
CUSTOMER_ID=$(curl -s -H "$H" -H "$J" -d '{"name":"KDT","description":"Development customer"}' \
  $GATA/api/v1/customers | jq -r .id)

PROJECT_ID=$(curl -s -H "$H" -H "$J" -d '{"name":"AWE Manuals","description":"AWE technical manuals"}' \
  $GATA/api/v1/customers/$CUSTOMER_ID/projects | jq -r .id)

echo "customer $CUSTOMER_ID  project $PROJECT_ID"
```

The names must be unique: a second customer called `KDT` answers 409. To find the ids again later:

```bash
curl -s -H "$H" "$GATA/api/v1/customers?name=KDT" | jq '.[] | {id, name}'
curl -s -H "$H" $GATA/api/v1/customers/$CUSTOMER_ID/projects | jq '.[] | {id, name}'
```

## 5. Project ingestion settings (optional)

With no settings, step 30 picks the best-scoring extraction profile for each document, and runs go straight through to step 100.

```bash
# Built-in extraction profiles
curl -s -H "$H" $GATA/api/v1/extraction-profiles | jq '.[] | {id, name, version, description}'

# Use one profile for every document in the project
curl -s -X PUT -H "$H" -H "$J" -d '{"holdAfterStep":null,"candidateProfileIds":["<profile-id>"]}' \
  $GATA/api/v1/projects/$PROJECT_ID/ingestion-settings | jq

# Or stop every run after MinerU (step 20) to look at the parse before spending model calls
curl -s -X PUT -H "$H" -H "$J" -d '{"holdAfterStep":20,"candidateProfileIds":[]}' \
  $GATA/api/v1/projects/$PROJECT_ID/ingestion-settings | jq
```

With a hold, release the runs when ready (section 9).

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

Accepted types: pdf, png, jpg, jpeg, doc, docx, ppt, pptx, odt, odp, rtf, epub, html, htm (MinerU, step 20), and md, markdown, txt, csv, tsv, xlsx, xls (GATA, step 21).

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

Refresh the summary and active attempts every 5 seconds:

```bash
while true; do clear
  curl -s -H "$H" "$GATA/api/v1/pipeline/summary?projectId=$PROJECT_ID" | jq -c '{total, states}'
  curl -s -H "$H" "$GATA/api/v1/pipeline/active" | jq -r '.[] | [.document, "\(.step) \(.stepCode)", "\(.elapsedSeconds)s", "\(.itemsDone // "-")/\(.itemsTotal // "-")"] | @tsv'
  sleep 5
done
```

From PowerShell, `scripts/watch-pipeline.ps1` shows the same as tables.

A run is finished when its state is `COMPLETED` (step 100). Searches find a document once its run is completed: that run becomes the document's active run.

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
curl -s -X POST -H "$H" "$GATA/api/v1/runs/$RUN_ID/refresh?fromStep=27&mode=FAILED" | jq '{currentStep, stepStatus}'

# The same for every document of the project
curl -s -X POST -H "$H" "$GATA/api/v1/projects/$PROJECT_ID/refresh?fromStep=60&mode=STALE" | jq

# HELD runs: release one, or the whole project (which also removes the project's hold)
curl -s -X POST -H "$H" $GATA/api/v1/runs/$RUN_ID/release | jq '{currentStep, stepStatus}'
curl -s -X POST -H "$H" $GATA/api/v1/projects/$PROJECT_ID/ingestion/release | jq
```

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

`scripts/evaluate-search.ps1` does the same from PowerShell and prints the grid.

## 11. Clean up without a full reset (development API)

Needs `GATA_DEV_API_ENABLED=true`.

```bash
curl -s -X DELETE -H "$H" $GATA/api/v1/dev/projects/$PROJECT_ID | jq      # project, documents, runs, objects
curl -s -X DELETE -H "$H" $GATA/api/v1/dev/customers/$CUSTOMER_ID | jq    # customer and everything below it
curl -s -H "$H" $GATA/api/v1/dev/orphan-objects | jq                      # bucket folders no project owns
```

Both deletes answer 409 while a run of theirs is in progress.

## 12. Customer and project keys

A customer key reaches every project of its customer; a project key reaches one project. Each is `READ` or `WRITE`, expires, and is shown only once, in the answer that creates it. Only a platform key or a customer `WRITE` key of the same customer creates keys, and a key never creates one with a higher level or a later expiry than its own. The rules are in [key-management-plan.md](key-management-plan.md).

Which key is this?

```bash
curl -s -H "$H" $GATA/api/v1/whoami | jq          # scope PLATFORM, keyRef config[0]
```

A customer key, for a tool that manages the customer's projects. Without `expiresAt` it expires after `GATA_KEYS_DEFAULT_LIFETIME` (90 days):

```bash
jq -n '{title: "KDT automation", ownerContact: "ops@kdt.example", scope: "CUSTOMER", level: "WRITE"}' \
  | curl -s -H "$H" -H "$J" -d @- $GATA/api/v1/customers/$CUSTOMER_ID/api-keys | tee /tmp/customer-key.json \
  | jq '.apiKey | {id, keyPrefix, scope, level, expiresAt}'
CUSTOMER_KEY=$(jq -r .key /tmp/customer-key.json)
```

The key (`gak_...`) is in `.key` and nowhere else: put it in the tool's secret store, then delete `/tmp/customer-key.json`.

A read-only project key for a dashboard, made with the customer key and expiring in 30 days:

```bash
jq -n --arg p "$PROJECT_ID" --arg e "$(date -u -d '+30 days' +%FT%TZ)" \
   '{title: "Manuals dashboard", ownerContact: "ops@kdt.example", scope: "PROJECT", projectId: $p,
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
| 401 | No key, or an unknown, revoked, expired or wrong-address key. The answer is the same for all of them; the key's events say which |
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
