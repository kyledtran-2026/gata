# Learning extraction profiles

How to find the extraction profiles that fit a project's documents with a learning session: collect samples, let GATA propose profiles, review and accept them, and apply them to the project. The design and its reasons are in `claude/extraction-learning-plan.md`; profiles themselves are described in `claude/mineru-content-list-extraction.md`, section 3.

## 1. What a session does

An extraction profile tells step `chunk` (400), and the table steps before it, how a document family marks its headings. A project that uses the wrong profile still ingests, but its sections, breadcrumbs and chunk boundaries are wrong, and search cites the wrong places.

A learning session puts the project in `LEARNING` mode:

1. Every new upload stops after parsing (`parse_mineru` or `parse_authored`) and becomes a **sample**. Parsing is the expensive part MinerU does once; nothing after it runs yet, so no model calls are spent on a profile that will change.
2. **Analysis** groups the samples into document families, sets aside a third of each family as **holdout** documents, and makes **proposals** per family:
   - `EXISTING`: the best existing profile the customer may use;
   - `DETERMINISTIC`: a profile induced from the numbering the documents use (`induced-…`);
   - `LLM`: a profile written by the chat model, starting from the best existing one (`llm-…`).
3. A person reviews the proposals, accepts some (a generated one becomes a customer profile), and **applies** them: they become the project's candidate profiles, the hold is cleared, and the held runs continue at their next step without parsing again.

The project returns to `ACTIVE` mode when the session is applied or cancelled. Every session stays recorded with its samples, report and proposals.

## 2. When to learn

- **A new project**, before its first real upload.
- **A new document family** in an existing project: a new vendor, a new manual series, a different numbering style.
- **When the fit report suggests it** (section 11): too many recent documents fit their profile weakly.

A project whose documents all score well with a built-in profile (`mil-std` for military-style technical manuals, `generic` for title-block headings) does not need a session; pin that profile in the ingestion settings instead (`claude/dev-runbook.md`, section 5).

## 3. Before you start

The commands use the shell setup of `claude/dev-runbook.md`, section 2 (`$GATA`, `$H`, `$J`) and the customer and project of its section 4 (`$CUSTOMER_ID`, `$PROJECT_ID`).

| Operation | Key needed |
|---|---|
| Start, upload, analyze, move or exclude samples, preview, reject, apply, cancel | `WRITE` key of the project, its customer, or a platform key |
| Read the session, report, proposals, fit report and suggestions | `READ` key of the project or customer |
| Accept a proposal | Customer `WRITE` key or a platform key: accepting adds a profile to the customer's profiles |

The analysis runs as a background job on any GATA instance with `LEARNING_JOB_ENABLED=true` (the default). The `LLM` method needs the chat server; `DETERMINISTIC` needs no model.

## 4. Start a session and upload samples

```bash
SESSION_ID=$(curl -s -H "$H" -H "$J" -d '{"method":"BOTH"}' \
  $GATA/api/v1/projects/$PROJECT_ID/learning-sessions | jq -r .session.id)
curl -s -H "$H" $GATA/api/v1/projects/$PROJECT_ID/ingestion | jq '{mode, learningSessionId}'   # LEARNING
```

| `method` | Proposals | When |
|---|---|---|
| `DETERMINISTIC` (default) | `EXISTING` and induced | Numbered documents; no model calls; reproducible |
| `LLM` | `EXISTING` and model-written | Unnumbered or unusual headings the numbering templates cannot describe |
| `BOTH` | All three, on the same samples and holdout | Comparing the two methods; the safest first session on a new family |

The method is the session's default; each analysis may name another. Without a body the session uses `gata.learning.default-method`.

The session sets the project's hold point to `parse_authored` (210), the last parsing step. A run waits when its next step comes after the hold, so a PDF stops after `parse_mineru` (200), a Markdown, text or spreadsheet file after `parse_authored`, and an image after `upload`.

A project has at most one open session: a second start answers 409. While it is open the session owns the project's hold point, so `PUT …/ingestion-settings` with a different `holdAfterStep` answers 409; candidate profiles can still change.

Upload 10 to 20 documents that represent the project: every family it will hold, roughly in proportion, and the awkward ones (appendix volumes, vendor manuals bound into a larger one). Upload as usual (`claude/dev-runbook.md`, section 6); each upload becomes a sample of the session. Fewer than 10 parsed samples still analyze, with a warning; at most 50 are used.

Documents the project already parsed can be samples too, without uploading them again:

```bash
jq -n --argjson ids '["<document-id>", "<document-id>"]' '{documentIds: $ids}' \
  | curl -s -H "$H" -H "$J" -d @- $GATA/api/v1/learning-sessions/$SESSION_ID/samples | jq .counts
```

## 5. Watch the samples parse

```bash
curl -s -H "$H" $GATA/api/v1/learning-sessions/$SESSION_ID \
  | jq '{status: .session.status, counts, samples: [.samples[] | {filename, state, excludedReason}]}'
```

| Sample state | Meaning |
|---|---|
| `WAITING` | Uploaded, parsing not finished |
| `PARSED` | Parsed and held; ready for analysis |
| `FAILED` | Parsing failed, or the run is gone; see the run's attempts (`claude/dev-runbook.md`, section 13) |
| `EXCLUDED` | Left out, with `excludedReason` |

Uploaded images (png, jpg) have no parsing step and no headings: they are excluded as `IMAGE` at once, and their runs wait for the session to close like the others.

## 6. Analyze

```bash
curl -s -H "$H" -H "$J" -d '{"method":"BOTH"}' $GATA/api/v1/learning-sessions/$SESSION_ID/analyze | jq '{status: .session.status}'
```

The answer is 202 with status `ANALYZING`. At least two samples must be parsed (409 otherwise); samples still parsing are left out and listed in the report, and the next analysis includes them. Poll the session until its status is `PROPOSED`:

```bash
until [ "$(curl -s -H "$H" $GATA/api/v1/learning-sessions/$SESSION_ID | jq -r .session.status)" != "ANALYZING" ]; do sleep 15; done
```

How long it takes: scoring every sample with every profile takes about half a second per document and profile. Induction scores up to `max-evaluations` (300) candidate profiles on up to `max-documents` (8) samples per group, so a group can take up to some 20 minutes; it usually stops earlier, when no change gains more. The chat model's rounds take as long as the server needs for three to nine answers per group. The log line of each proposal gives its time.

An analysis that fails returns the session to `COLLECTING` with the reason in `session.error`, and keeps the last good report. A session cancelled during analysis stops the analysis. If the instance running it stops, another instance takes it over when its lease expires.

## 7. Read the report

```bash
curl -s -H "$H" $GATA/api/v1/learning-sessions/$SESSION_ID/report > /tmp/report.json

jq '.report | {analysisNo, method, samplesUsed, warnings, waiting: [.waiting[].filename], excluded: [.excluded[] | "\(.filename): \(.reason)"]}' /tmp/report.json
jq -r '.report.groups[] | "group \(.groupNo)\(if .small then " (small)" else "" end): \([.documents[] | "\(.filename) [\(.role)]"] | join(", "))"' /tmp/report.json
jq -r '.proposals[] | [.groupNo, .generator, .status, .trainScore, (.holdoutScore // "-"), .baselineTrainScore, (.baselineHoldoutScore // "-"),
        (.agreement // "-"), (.baselineAgreement // "-"), (.flags | join(","))] | @tsv' /tmp/report.json
```

### Groups and exclusions

A **group** is a document family that one profile should serve: documents whose best profiles and scores are alike. Groups are numbered from 1, largest first. Each document is `TRAIN` or `HOLDOUT`: a third of a group of four or more is held out (chosen by a hash of the document id, so the split is the same every time), and the generators never see holdout documents. A group of three or fewer has no holdout.

| Exclusion | Why | What to do |
|---|---|---|
| `NO_STRUCTURE` | No profile finds headings: best score below 0.3 and fewer than 0.2 sections per page. Foldout drawing volumes are the usual case | Nothing; they are chunked as drawings. To learn from one anyway, move it to a group (section 10) |
| `PARSE_FAILED` | The sample's parsing failed | Fix and retrigger the run; the next analysis includes it |
| `IMAGE` | An uploaded image | Nothing |
| `EXCLUDED_BY_USER` | A person excluded it | Add it again to include it |

### Proposal columns

| Field | Meaning |
|---|---|
| `generator` | `EXISTING`, `DETERMINISTIC` or `LLM` |
| `trainScore`, `holdoutScore` | Mean `ProfileScore` of the proposal on the group's training and holdout documents (0 to 1; `mineru-content-list-extraction.md`, section 3). Holdout is the honest one: the generators did not see those documents |
| `baselineTrainScore`, `baselineHoldoutScore` | The same for the group's `EXISTING` proposal, so each generated proposal is compared with what the project would get anyway |
| `agreement`, `baselineAgreement` | Outline agreement: the share of chapter-page labels ("6-11") whose chapter is where the structure puts the page, and of contents entries found as headings of the same number. It checks the top levels, which the score cannot see. Null when the documents have neither |
| `flags` | Below |
| `source` | The generated profile's YAML, with the evidence of each rule in comments; null on `EXISTING`, whose profile is `baselineProfileId` |
| `model` | For `LLM`: model, prompt version, prompt and output tokens |
| `evidence` | Each document's score and agreement, the ranking of every existing profile on the group, and for a generated proposal how it was found (`generation`) |

### Flags

| Flag | Meaning | Usually |
|---|---|---|
| `NOT_BETTER` | A generated proposal that does not beat the existing profile by `proposal-margin` (0.05) on holdout, or on training without a holdout | Accept the `EXISTING` proposal |
| `LOWER_AGREEMENT` | Its outline agreement is below the existing profile's by more than `agreement-tolerance` (0.1), or it has none where the existing profile had one. A higher score with lower agreement usually means finer headings found at the cost of wrong chapters | Preview it before trusting the score |
| `UNVALIDATED` | The group has no holdout (three documents or fewer): the scores are on documents the generator saw | Add samples of the family, or preview carefully |
| `SMALL_GROUP` | Fewer than `min-group-size` (3) documents and no family to join | Add samples, or move the document into the group it belongs to |

`EXISTING` proposals are made whatever the method. A generator that finds nothing for a group (no numbering it can describe, or no profile better than none) makes no proposal, and the report's `warnings` say so.

## 8. Review a proposal

```bash
PROPOSAL_ID=$(jq -r '[.proposals[] | select(.groupNo == 1 and .generator == "DETERMINISTIC")][0].id' /tmp/report.json)

# The proposal, and its YAML with the evidence comments
curl -s -H "$H" $GATA/api/v1/learning-sessions/$SESSION_ID/proposals/$PROPOSAL_ID | jq -r .source

# What it makes of one sample: outline, score, agreement, diagnostics
DOC_ID=$(jq -r '.report.groups[0].documents[] | select(.role == "HOLDOUT") | .documentId' /tmp/report.json | head -1)
curl -s -H "$H" "$GATA/api/v1/learning-sessions/$SESSION_ID/proposals/$PROPOSAL_ID/preview?documentId=$DOC_ID" \
  | jq '{filename, score, agreement, diagnostics, outline: .outline[0:60]}'
```

Preview two or three samples per group, holdout ones first. Look at:

- **The top of the outline.** Chapters and appendices in the right order, each with its own sections; nothing that belongs in an appendix hanging under the last chapter.
- **Headings that are not headings.** Procedure steps ("6 Click OK"), table rows or figure callouts promoted to sections. The diagnostics count numbers out of sequence and empty headings.
- **The largest section.** A section holding most of the document means a heading level was missed.

The comments in the YAML say why each rule is there: how many heading candidates it covers, what share of them count up in sequence, and three examples from the samples (induction), or the model's reason (LLM). A rule with low support or examples that are not headings is the first to remove.

### Editing

A generated proposal can be edited before it is accepted. Save the YAML, edit it, and preview the edit on a sample; nothing is stored:

```bash
curl -s -H "$H" $GATA/api/v1/learning-sessions/$SESSION_ID/proposals/$PROPOSAL_ID | jq -r .source > /tmp/proposal.yaml
# edit /tmp/proposal.yaml
curl -s -H "$H" -H "Content-Type: application/yaml" --data-binary @/tmp/proposal.yaml \
  $GATA/api/v1/documents/$DOC_ID/extraction-preview | jq '{score, agreement, diagnostics, outline: .outline[0:60]}'
curl -s -H "$H" -H "Content-Type: application/yaml" --data-binary @/tmp/proposal.yaml \
  $GATA/api/v1/extraction-profiles/validate | jq      # every problem with its path
```

An edit is not scored on the whole group in the request, because that means building every sample. Once accepted it is a stored profile, and the next analysis ranks it with the other existing profiles.

## 9. Accept or reject

```bash
# A generated proposal as it is, under a name of your choice
jq -n '{name: "peterbilt-service"}' \
  | curl -s -H "$H" -H "$J" -d @- $GATA/api/v1/learning-sessions/$SESSION_ID/proposals/$PROPOSAL_ID/accept \
  | jq '{status: .proposal.status, profile: .profile | {id, name, version}, created, edited}'

# Or the edited YAML
jq -n --rawfile y /tmp/proposal.yaml '{name: "peterbilt-service", yaml: $y}' \
  | curl -s -H "$H" -H "$J" -d @- $GATA/api/v1/learning-sessions/$SESSION_ID/proposals/$PROPOSAL_ID/accept | jq

# Reject
curl -s -X POST -H "$H" $GATA/api/v1/learning-sessions/$SESSION_ID/proposals/$PROPOSAL_ID/reject | jq .status
```

- **Accepting a generated proposal** saves it as a profile of the customer, with the comments, and marks the proposal `ACCEPTED`. `name` replaces the `name:` line of the YAML; without it the generated name stays. Saving the same YAML under an existing name returns that version (`created: false`), and different YAML under it adds the next version. Invalid YAML is a 400 listing every problem.
- **Accepting an `EXISTING` proposal** saves nothing, because its profile is already stored; it refuses `name` and `yaml`, since an edited existing profile is a new profile (accept a generated proposal, or save it with `POST /customers/{customerId}/extraction-profiles`).
- A proposal can be accepted again with another edit, rejected after being accepted, or accepted after being rejected. A profile already saved stays the customer's.
- More than one proposal of a group may be accepted: the project gets both as candidates, and each document uses the one that scores better on it.
- Accepted and rejected proposals keep their status through later analyses. A new analysis marks only the undecided ones `SUPERSEDED`, and a superseded proposal can no longer be decided.
- Nothing can be decided while an analysis runs (409) or after the session is closed (409).

## 10. Adjust the samples and analyze again

```bash
# Move a sample to group 2; it and that group stay together in later analyses
curl -s -X PUT -H "$H" -H "$J" -d '{"groupNo": 2}' $GATA/api/v1/learning-sessions/$SESSION_ID/samples/$DOC_ID | jq .counts
# A group number no group has starts a group of its own; null lets grouping decide again
curl -s -X PUT -H "$H" -H "$J" -d '{"groupNo": null}' $GATA/api/v1/learning-sessions/$SESSION_ID/samples/$DOC_ID | jq .counts

# Exclude a sample; adding it again (section 4) includes it
curl -s -X DELETE -H "$H" $GATA/api/v1/learning-sessions/$SESSION_ID/samples/$DOC_ID | jq .counts
```

A move pins the sample: samples with the same pin are always grouped together, and different pins never are. A pinned sample is never excluded as `NO_STRUCTURE`. Moves and exclusions are refused while an analysis runs.

Analyze again after moving or adding samples. A session can be analyzed as often as needed while it is open, and uploads during `PROPOSED` become samples of the next analysis.

## 11. Apply

```bash
# The accepted proposals' profiles become the project's candidates
curl -s -X POST -H "$H" $GATA/api/v1/learning-sessions/$SESSION_ID/apply \
  | jq '{status: .session.session.status, runsReleased, rerun}'

# Or name the candidates yourself (existing profiles, accepted ones, or both)
jq -n --argjson ids '["<profile-id>", "<profile-id>"]' '{candidateProfileIds: $ids}' \
  | curl -s -H "$H" -H "$J" -d @- $GATA/api/v1/learning-sessions/$SESSION_ID/apply | jq '{runsReleased, rerun}'
```

Apply sets the candidates, clears the hold and releases the held runs in one step. Without a body it uses every profile of the session's accepted proposals, and with none accepted it answers 400. A project has at most 10 candidates. The session becomes `APPLIED`; its report stays as it was, as the record of what was decided and from what.

The released runs continue at their next step (`describe_images`, 300, for a PDF), and their step `chunk` records the profile it chose. Check the first ones:

```bash
curl -s -H "$H" "$GATA/api/v1/pipeline/runs?projectId=$PROJECT_ID&latest=true" | jq -r '.[] | [.state, "\(.step) \(.stepCode)", .document] | @tsv'
curl -s -H "$H" $GATA/api/v1/pipeline/runs/$RUN_ID/attempts \
  | jq '.[] | select(.stepCode == "chunk") | .details | {profile, extractionScore, extractionAgreement}'
```

### Completed documents

Documents the project completed before the session keep the profile their run recorded. `rerun.documents` in the apply response counts those that certainly get another profile on their next run, and `rerun.suggestions` is where to see them:

```bash
curl -s -H "$H" "$GATA/api/v1/projects/$PROJECT_ID/extraction-profiles/rerun-suggestions?offset=0&limit=50" \
  | jq '{checked, more, notes, suggestions: [.suggestions[] | {filename, runId, from: "\(.recorded.name) v\(.recorded.version)", to: "\(.next.name) v\(.next.version)", recordedScore, nextScore, fromStep}]}'
```

Each page checks up to `limit` (at most 200) completed documents in file-name order and lists those whose next run would use another profile, with both scores and the step to refresh from; `more` says whether to ask again from `offset + checked`. Nothing runs by itself: refresh the documents worth it, one by one or by a script over the list:

```bash
curl -s -X POST -H "$H" "$GATA/api/v1/runs/<runId>/refresh?fromStep=<fromStep>&mode=FAILED" | jq '{currentStep, stepStatus}'
```

`fromStep` is the first step that builds the structure (`reread_table_pages`, 310, for a PDF; `chunk`, 400, for a file without table steps): the profile is chosen again only when every step that builds the structure runs again. With mode `FAILED`, page reads and table descriptions are kept where the tables did not change, so the refresh costs mainly the chunks and what is built on them. A document whose own profile is set (`PUT /documents/{id}/extraction-profile`) is never suggested.

## 12. Cancel

```bash
curl -s -X POST -H "$H" "$GATA/api/v1/learning-sessions/$SESSION_ID/cancel?release=true" | jq '{runsReleased}'
```

Cancelling clears the hold and returns the project to `ACTIVE` without changing its candidates. With `release=true` (the default) the held runs continue with the profiles the project already has. With `release=false` they stay held, for a person to release later with `POST /projects/{projectId}/ingestion/release` or one by one with `POST /runs/{runId}/release`; uploads from then on are no longer held.

## 13. Watching the fit in ACTIVE mode

Step `chunk` records on each run how well its profile fit: the score and outline agreement of the structure it chunked (also in the step's details). The project's fit report reads them:

```bash
curl -s -H "$H" "$GATA/api/v1/projects/$PROJECT_ID/extraction-fit" \
  | jq '{documents, unscored, learningSuggested, reason, profiles: [.profiles[] | {name, version, documents, meanScore, meanAgreement, weak}],
         recent: .recent | {documents, weakCount, weakShare, weak: [.weak[] | {filename, profileName, score, agreement}]}}'
curl -s -H "$H" "$GATA/api/v1/projects/$PROJECT_ID/extraction-fit?since=2026-12-01T00:00:00Z" | jq '{documents, learningSuggested, reason}'
```

| Field | Meaning |
|---|---|
| `profiles` | Per profile: documents scored, mean score, mean agreement, and how many fit weakly (score below `weak-score`, 0.5) |
| `recent` | The last `window` (50) scored documents by completion: how many fit weakly, their share, and the weak ones |
| `learningSuggested` | True when the window holds at least `min-documents` (10) and more than `suggest-share` (20%) of it fits weakly; `reason` says why in words |
| `unscored` | Documents without a score: images, and runs completed before step `chunk` recorded the fit (they get one when it runs again) |
| `openSessionId` | The open session, if any; a project with one is not suggested another |

The report covers the active runs of the project's active documents. It only suggests; a person starts the session, usually with the weak documents of `recent.weak` as samples (section 4, adding parsed documents).

## 14. Worked example: Peterbilt service manuals

The Peterbilt Trucks customer and its Service Manuals project from `claude/dev-runbook.md`, section 4. The project will hold body-builder manuals, chassis service manuals and electrical troubleshooting guides. The scores below show what a report looks like and how to read it; they are not measured results.

1. **Start** a session with `BOTH`, since no profile has been tried on these manuals.
2. **Upload** 16 PDFs: 6 chassis service manuals, 5 body-builder manuals, 3 electrical troubleshooting guides, and 2 wiring diagram books. Watch until all 16 are `PARSED`.
3. **Analyze.** The report shows:
   - the 2 wiring diagram books excluded as `NO_STRUCTURE`;
   - group 1: the 6 service manuals (4 `TRAIN`, 2 `HOLDOUT`), whose best existing profile is `generic`;
   - group 2: the 5 body-builder manuals (4 and 1);
   - group 3: the 3 troubleshooting guides, no holdout.
4. **Read the proposals.**

   | Group | Generator | Holdout | Baseline holdout | Agreement | Baseline agreement | Flags |
   |---|---|---|---|---|---|---|
   | 1 | `EXISTING` (`generic`) | 0.52 | 0.52 | 0.71 | 0.71 | |
   | 1 | `DETERMINISTIC` | 0.81 | 0.52 | 0.93 | 0.71 | |
   | 1 | `LLM` | 0.78 | 0.52 | 0.90 | 0.71 | |
   | 2 | `EXISTING` (`generic`) | 0.74 | 0.74 | — | — | |
   | 2 | `DETERMINISTIC` | 0.76 | 0.74 | — | — | `NOT_BETTER` |
   | 3 | `EXISTING` (`generic`) | — | — | — | — | `UNVALIDATED` |
   | 3 | `LLM` | — | — | — | — | `UNVALIDATED` |

   - Group 1: both generated profiles beat `generic` clearly, on holdout and agreement. The induced one is slightly better and has the more readable evidence.
   - Group 2: `generic` already fits; the induced profile gains 0.02, below the margin.
   - Group 3: no holdout, so its scores are on documents the generator saw; the induction found no numbering to work with and made no proposal (a warning says so), while the model wrote one for the bold run-in headings.
5. **Review.** Preview the group 1 induced proposal on both holdout manuals: chapters ("SECTION 4 BRAKES") at the top, the numbered procedures ("4.3.2 Adjusting the slack adjusters") below them, the "NOTE" and "CAUTION" labels as admonitions. Preview the group 3 `LLM` proposal on each of the three guides; on one it makes each fault code a section, which is right for troubleshooting.
6. **Accept** the group 1 induced proposal as `peterbilt-service`, the group 2 `EXISTING` proposal, and the group 3 `LLM` proposal as `peterbilt-troubleshooting` after previewing it.
7. **Apply** without a body: the candidates are `peterbilt-service`, `generic` and `peterbilt-troubleshooting`, and 16 runs are released at `describe_images`. Each document gets the candidate that scores best on it.
8. **Later**, the fit report shows `learningSuggested: true` after a batch of transmission manuals arrives with a different numbering. A new session with those documents as samples proposes a fourth profile.

## 15. Troubleshooting

| Symptom | Cause | What to do |
|---|---|---|
| Start answers 409 | A session is already open | `GET /projects/{projectId}/learning-sessions` lists sessions newest first; use or cancel the open one |
| Settings PUT answers 409 | A session owns the hold | Apply or cancel the session; candidates can still be changed |
| Analyze answers 409 | Fewer than two parsed samples, or an analysis already running | Wait for parsing; see the sample states |
| Session back in `COLLECTING` with `error` | The analysis failed | Read `session.error`; fix and analyze again. The last good report is kept |
| No generated proposal for a group | No numbering the templates describe, no rule that improves the score, or the generator failed on the group | Read `report.warnings`; try `LLM` for unnumbered headings |
| Every generated proposal is `NOT_BETTER` | An existing profile already fits | Accept the `EXISTING` proposals |
| A group of one, `SMALL_GROUP` | A family with too few samples, or a stray document | Upload more of that family, or move the document into its group |
| A family split over two groups | The samples differ in what the profiles find (a volume with page labels and one without) | Move the samples into one group and analyze again |
| Warning that the chat server is unavailable | The `LLM` generator stopped for the rest of the analysis | `DETERMINISTIC` proposals stand; analyze again with `LLM` once `GET /services` shows the chat server is back |
| `LLM` group failed with parser problems | No round produced a valid profile after its repairs | The warning lists the last problems; another model, or `DETERMINISTIC` |
| Accept answers 403 | A project key | Use a customer `WRITE` key or a platform key |
| Accept answers 400 | Invalid YAML, or `name`/`yaml` on an `EXISTING` proposal | The problem list names each path |
| Accept or reject answers 409 | The proposal was superseded, an analysis is running, or the session is closed | Decide on the proposals of the latest analysis |
| Apply answers 400 | No proposal accepted and no list given | Accept at least one, or pass `candidateProfileIds` |
| Project stuck in `LEARNING` | A session was left open | Apply it, or cancel it with `release=true` |

## 16. Settings

`gata.learning.*` in `application.yaml`:

| Setting | Default | Meaning |
|---|---|---|
| `job-enabled` (`LEARNING_JOB_ENABLED`) | true | This instance runs analyses |
| `poll-interval`, `lease-duration`, `heartbeat-interval` | 10s, 5m, 1m | The analysis job's claim and lease |
| `min-samples`, `max-samples` | 10, 50 | Warning below; most samples used |
| `holdout-share` | 0.33 | Share of a group held out |
| `min-group-size`, `group-distance`, `small-group-distance` | 3, 0.5, 0.6 | Grouping |
| `no-structure-score`, `min-headings-per-page` | 0.3, 0.2 | `NO_STRUCTURE` exclusion |
| `same-profile-margin` | 0.1 | Samples with the same clear best profile are grouped first |
| `proposal-margin`, `agreement-tolerance` | 0.05, 0.1 | `NOT_BETTER`, `LOWER_AGREEMENT` |
| `default-method` | `DETERMINISTIC` | Method of a session started without one |
| `induction.min-support`, `.max-evaluations`, `.max-documents` | 0.02, 300, 8 | Induction |
| `llm.max-rounds`, `.max-repairs`, `.heading-samples`, `.max-tokens` (`LLM_LEARNING_MAX_TOKENS`) | 3, 2, 150, 8192 | The chat model's rounds and calls |
| `fit.weak-score`, `.window`, `.suggest-share`, `.min-documents` | 0.5, 50, 0.2, 10 | The fit report |

## 17. Endpoints

| Endpoint | Does |
|---|---|
| `POST /projects/{projectId}/learning-sessions` `{"method"}` | Start a session (201) |
| `GET /projects/{projectId}/learning-sessions` | Sessions, newest first |
| `GET /learning-sessions/{sessionId}` | Status, sample counts and samples |
| `POST /learning-sessions/{sessionId}/samples` `{"documentIds"}` | Add documents of the project, or include excluded ones again |
| `PUT /learning-sessions/{sessionId}/samples/{documentId}` `{"groupNo"}` | Move and pin a sample |
| `DELETE /learning-sessions/{sessionId}/samples/{documentId}` | Exclude a sample |
| `POST /learning-sessions/{sessionId}/analyze` `{"method"}` | Analyze (202) |
| `GET /learning-sessions/{sessionId}/report` | The last analysis's report and proposals |
| `GET /learning-sessions/{sessionId}/proposals/{proposalId}` | One proposal |
| `GET …/proposals/{proposalId}/preview?documentId=` | The proposal on one sample |
| `POST …/proposals/{proposalId}/accept` `{"name", "yaml"}` | Accept (customer key) |
| `POST …/proposals/{proposalId}/reject` | Reject |
| `POST /learning-sessions/{sessionId}/apply` `{"candidateProfileIds"}` | Apply; without a body, the accepted proposals |
| `POST /learning-sessions/{sessionId}/cancel?release=` | Cancel |
| `POST /documents/{documentId}/extraction-preview` (YAML body) | Preview an unsaved profile |
| `GET /projects/{projectId}/extraction-profiles/rerun-suggestions?offset=&limit=` | Completed documents that would get another profile |
| `GET /projects/{projectId}/extraction-fit?since=` | The fit report |

Access per endpoint is in `claude/key-management-plan.md`.
