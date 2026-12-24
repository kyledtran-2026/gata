# Learning extraction profiles

A project in LEARNING mode stops its new uploads after parsing, collects them as samples, and proposes the extraction profiles that fit them: existing profiles where one fits, and new profiles written by deterministic induction, by the chat model, or both. A person compares the proposals, accepts some, and applies them; the held runs then continue at their next step without parsing again. Every session is recorded, so a project's profile choice can be explained later and the two generation methods can be compared over many sessions.

Two foundations come first, because the learning work touches steps and adds new coded values: pipeline steps become a named enum, and every coded value GATA stores or returns (statuses, kinds, reasons) is catalogued in one place and served to the UI.

## 1. Goals

**Foundations**

- Every pipeline step is a constant of one `Step` enum with its id, code, phase and service. Code, logs, configuration and APIs name steps by enum or code; the number remains only where steps are stored and ordered.
- Every coded value (a column with a fixed set of values, a JSON field with one, a YAML vocabulary) is a Java enum implementing `CodedValue`, with a stable code, a label and a description.
- `GET /api/v1/enums` serves all of them, so the UI translates any value it meets without its own copy.
- At startup, GATA checks that the database's step catalog and every `CHECK (... IN (...))` list match their enums, and refuses to start when they differ.

**Learning**

- A project has a mode: `ACTIVE` (normal) or `LEARNING` (an open learning session). The mode is derived from the session, never stored twice.
- Starting a session sets the hold point to `parse_authored` (210), the last parsing step, so every document type stops right after its own parsing step; documents uploaded while it is open are its samples. Parsed documents of the project can be added as samples too.
- Analysis groups the samples into document families, leaves out documents with no structure to find, and makes proposals per family:
  - `EXISTING`: the best-scoring profile the customer may use;
  - `DETERMINISTIC`: a profile induced from heading shapes and tuned against the score (the default);
  - `LLM`: a profile written by the chat model, starting from the closest existing profile.
- `method: BOTH` runs both generators on the same samples and the same split, so the report compares them directly.
- A proposal is never a profile until a person accepts it. Accepting saves it as a customer profile version; applying sets the project's candidates, clears the hold, and releases the runs.
- Everything needed to reproduce a proposal is recorded: samples, split, method, generator version, model, prompt version, scores.

## 2. Steps and coded values

### The `Step` enum

```java
public enum Step implements CodedValue {
    UPLOAD(100, "upload", Phase.INTAKE, null, "Upload", "File stored in the object store and registered"),
    PARSE_MINERU(200, "parse_mineru", Phase.PARSING, ModelService.MINERU, "Parsing (MinerU)", "..."),
    PARSE_AUTHORED(210, "parse_authored", Phase.PARSING, null, "Parsing (authored file)", "..."),
    DESCRIBE_IMAGES(300, "describe_images", Phase.ENRICHMENT, ModelService.VISION, "Image descriptions", "..."),
    REREAD_TABLE_PAGES(310, "reread_table_pages", Phase.ENRICHMENT, ModelService.VISION, "Table pages read again", "..."),
    EXTRACT_TABLES(320, "extract_tables", Phase.ENRICHMENT, ModelService.CHAT, "Tables", "..."),
    CHUNK(400, "chunk", Phase.CHUNKING, null, "Chunking", "..."),
    CONTEXT_LINES(500, "context_lines", Phase.POST_CHUNKING, ModelService.CHAT, "Context lines", "..."),
    QUESTIONS(600, "questions", Phase.POST_CHUNKING, ModelService.CHAT, "Questions", "..."),
    EMBED(700, "embed", Phase.INDEXING, ModelService.EMBEDDING, "Embedding", "..."),
    COMPLETED(1000, "completed", Phase.DONE, null, "Completed", "Processing completed");
    // id(), code(), phase(), service() (nullable), label(), description(), of(int), ofCode(String),
    // and toString() = "400 (chunk)", the form logs, errors and step details use.
}
```

- **Where the number stays.** Columns and arrays (`current_step`, `hold_after_step`, `steps`, `optional_steps`, `step`), the SQL seed and step lists, and JSON payloads, which keep `"currentStep": 400` and gain `"currentStepCode": "chunk"` next to it. Ordering by id, the gaps between ids and the array checks depend on the number.
- **Where it goes.** `Steps.java` is removed. `StepHandler.stepId()` becomes `Step step()`. Repositories convert with `Step.of(int)` at the boundary. `Phase` replaces the hundreds-digit convention. `ModelService` (from the lane plan) is read from `Step.service()`, so a step and its service are declared together.
- **Input.** A Spring `Converter<String, Step>` and a Jackson deserializer accept `400` or `chunk` in request parameters, request bodies and configuration (`gata.worker.lanes.llm.steps: [describe_images, ...]`, `holdAfterStep: "parse_mineru"`). The `DESCRIBE_IMAGES_TEXT` constant goes; the refresh endpoint's default becomes `"describe_images"`.
- **Check.** `StepCatalogVerifier` runs at startup and fails unless `gata_ingestion_steps` has exactly the enum's ids and codes. `StepsTest` becomes `StepTest` and checks the enum against the seed file in the build.

### Coded values

```java
/** A value GATA stores or returns from a fixed set, with what a person reads for it. */
public interface CodedValue {
    String code();          // as stored and sent; the constant name unless the column says otherwise
    String label();         // short, for a UI ("Retry scheduled")
    String description();   // one sentence
    default Map<String, Object> attributes() { return Map.of(); }   // Step: id, phase, service
}

/** Puts an enum in the catalog under a name and ties it to the columns that store it. */
@Target(ElementType.TYPE) @Retention(RetentionPolicy.RUNTIME)
public @interface Catalogued {
    String name();                       // "stepStatus"
    String description();
    String[] columns() default {};       // "gata_ingestion_runs.step_status"
}
```

- `CodedValue` and `@Catalogued` live in `gata-core` (`net.peaxy.gata.core.catalog`), so enums of the release format (chunk kinds, vector variants, release channels) are shared with GATA-CHAT. Enums only GATA-IN uses stay in `gata-intake`.
- Labels and descriptions are written in the enum constants, in English, so a value and its text are declared together and the compiler checks every constant has them. Translation is left for later (a message bundle keyed by catalog name and code would override them).
- Codes are the stored values unchanged (`PENDING`, `halfvec`), so no data moves. Jackson keeps writing the code.
- `EnumCatalog` scans `net.peaxy.gata` for `@Catalogued` types at startup and refuses a type that is not an enum or does not implement `CodedValue`, two types with one name, two constants with one code, and an empty label or description.
- `CodedValueVerifier` reads every `CHECK` constraint of the schema (`pg_get_constraintdef`), takes each `column IN ('A', 'B')` list and each `column = 'A'` equality, and fails startup when the union of a column's values does not equal the codes of the enum that names that column, or when a listed column has no enum. Value sets that are a subset in a table (a step log status without `PENDING`) therefore get their own enum, which is what they are.

### Inventory

Every enum below is catalogued, and the verifier holds each stored column to its enum. Batches 1 to 5 and 2c give the classes behind each catalog name.

| Catalog name | Stored in | Values |
|---|---|---|
| `step` | step ids everywhere | 100 … 1000 |
| `phase` | (derived) | INTAKE, PARSING, ENRICHMENT, CHUNKING, POST_CHUNKING, INDEXING, DONE |
| `modelService` | `gata_service_status.service` | MINERU, CHAT, VISION, EMBEDDING |
| `stepStatus` | `gata_ingestion_runs.step_status` | PENDING, RUNNING, DONE, FAILED |
| `attemptStatus` | `gata_ingestion_step_log.status` | RUNNING, DONE, FAILED |
| `attemptOutcome` | `gata_ingestion_step_log.outcome` | DONE, SKIPPED, RETRY, GAVE_UP, FAIL, LEASE_LOST, INTERRUPTED, PAUSED |
| `stepResultStatus` | `gata_run_step_results.status` | DONE, PARTIAL, SKIPPED, FAILED |
| `refreshMode` | `gata_ingestion_runs.refresh_mode` | STALE, ALL, FAILED (NONE: not stored) |
| `documentStatus` | `gata_documents.status` | ACTIVE, RETIRED |
| `retireReason` | `gata_documents.retired_reason` | MISSING, MANUAL, PARENT |
| `sourceType` | `gata_sources.type` | UPLOAD, OBJECT_STORE, CONFLUENCE, GDRIVE, JIRA |
| `syncTrigger`, `syncStatus` | `gata_source_syncs` | SCHEDULE, API; RUNNING, DONE, BLOCKED, FAILED |
| `imageStatus`, `imageSkipReason`, `imageKind` | `gata_images` | DESCRIBED, SKIPPED, FAILED; TOO_SMALL, …; DIAGRAM … OTHER |
| `tablePageReason`, `tableReadMethod`, `tablePageStatus`, `rotation` | `gata_table_extractions` | MISSING_ROWS, IMAGE_TABLE, UNRELIABLE; VISION, TEXT_LAYER; READ, FAILED; 0, 90, 180, 270 |
| `tableCategory`, `descriptionStatus`, `tableSkipReason`, `tableKind`, `tableIssueType` | `gata_tables` | REAL_COMPLETE …; PENDING, DESCRIBED, SKIPPED, FAILED; NOT_A_DATA_TABLE …; PARTS_LIST … OTHER; ColumnMismatch … |
| `chunkKind` | `gata_chunks.kind` | TEXT, TABLE_DESCRIPTION, TABLE_ROWS, DRAWING, FIGURE |
| `sectionKind` | `gata_sections.kind` | ROOT, CHAPTER, APPENDIX, SECTION, NUMBERED, TITLED, NAVIGATION |
| `referenceKind` | `gata_chunk_references.kind` | SECTION, TABLE, FIGURE, DOCUMENT |
| `splitDecision`, `splitRule`, `projectSplitDecision`, `decisionSource` | split-word tables | JOIN, KEEP, UNDECIDED; VOCABULARY …; JOIN, KEEP; MODEL, REVIEWER |
| `generationStatus` | `gata_chunk_contexts.status`, `gata_chunk_question_sets.status` | DONE, FAILED |
| `vectorVariant` | `gata_chunk_embeddings.variant` | CONTENT, QUESTION |
| `failureItemType`, `failureKind` | `gata_llm_failures` | CHUNK, IMAGE, TABLE, TABLE_PAGE; TRUNCATED, INVALID_JSON, NO_USABLE_ANSWER, REJECTED, TIMED_OUT |
| `spaceStatus`, `pooling`, `distance`, `indexPrecision` | `gata_embedding_spaces` | BUILDING, ACTIVE, RETIRED; LAST_TOKEN, MEAN, CLS; COSINE; halfvec, vector |
| `canaryRole`, `checkContext` | canaries and checks | DOCUMENT, QUERY; REGISTER, STARTUP, EMBED_STEP, BACKFILL, MANUAL |
| `releaseChannel`, `releaseStatus`, `releaseExclusionReason` | releases | QA, VALIDATION, PRODUCTION; BUILDING … FAILED; NO_ACTIVE_RUN, NOT_EMBEDDED, QUESTIONS_MISSING |
| `feedbackArrival` | `gata_feedback_imports.arrived_via` | SIDELOAD, SYNC |
| `exportScope`, `exportStatus` | `gata_export_jobs` | CUSTOMER, PROJECT; PENDING, RUNNING, DONE, FAILED |
| `keyScope`, `accessLevel`, `revokeReason`, `keyEvent` | API keys | CUSTOMER, PROJECT; READ, WRITE; COMPROMISED, ROTATED, NOT_NEEDED; CREATED … PLATFORM_USED |
| `keyState` | API only (derived) | ACTIVE, EXPIRED, REVOKED |
| `profileSelection`, `profileSource`, `profileScope`, `questionProfileSource`, `questionSettingsLayer` | API only | ANY_VISIBLE, PINNED, BEST_OF_CANDIDATES; RUN, DOCUMENT, PROJECT, CANDIDATES, AUTO, DEFAULT; BUILTIN, CUSTOMER; PROJECT, DEFAULT; FAMILY, PROJECT, DEFAULT |
| `blockKind`, `unnumberedTitles`, `chunkExclusion`, `admonitionKind` | extraction profile YAML (heading kinds are `sectionKind`) | TITLE, PARAGRAPH; HEADING, BODY; NAVIGATION, REFERENCES, DECORATIVE_IMAGES; DANGER … TIP |
| `tableCandidateSource`, `tablePartStatus`, `textLayer`, `textOrientation` | API only (table classification preview) | TABLE_BLOCK, IMAGE_BLOCK; EXTRACTED … IMAGE_ONLY; NATIVE, OCR, NONE, UNKNOWN; HORIZONTAL, VERTICAL, UNKNOWN |
| `metricsBucket`, `failureSource`, `slowSort`, `runOutcome` | API only (metrics parameters) | HOUR, DAY, WEEK; ATTEMPT, ITEM; WALL_CLOCK, PROCESSING, PER_PAGE; COMPLETED, FAILED, OPEN |
| `searchMode`, `uploadAction`, `runState`, `stepPhase`, `completeness` | API only | as defined in the code |
| `learningSessionKind`, `learningStatus`, `proposalMethod` | `gata_learning_sessions.kind`, `.status`, `.method` | EXTRACTION_PROFILE; COLLECTING, ANALYZING, PROPOSED, APPLIED, CANCELLED; DETERMINISTIC, LLM, BOTH |
| `sampleRole`, `sampleExclusion` | `gata_learning_samples.role`, `.excluded_reason` | TRAIN, HOLDOUT; NO_STRUCTURE, PARSE_FAILED, IMAGE, EXCLUDED_BY_USER |
| `projectMode`, `sampleState` | API only (derived) | ACTIVE, LEARNING; WAITING, PARSED, FAILED, EXCLUDED |
| `proposalGenerator`, `proposalStatus` | `gata_learning_proposals.generator`, `.status` | EXISTING, DETERMINISTIC, LLM; PROPOSED, ACCEPTED, REJECTED, SUPERSEDED |
| `proposalFlag` | `gata_learning_proposals.flags` (an array, checked with `<@` in `V1_13`; the verifier does not read arrays) | UNVALIDATED, SMALL_GROUP, NOT_BETTER, LOWER_AGREEMENT |

`gata_images.kind`, `gata_images.skip_reason`, `gata_tables.kind` and `gata_tables.skip_reason` get their `CHECK` in `V1_11`, so the verifier covers them. The three values stored in JSON (`gata_tables.issues[].type`) are catalogued without a column.

**Numbers that stay numbers.** Thresholds and weights (`ProfileScore`'s 0.5 and 0.25, margins, `MAX_CANDIDATES`, the 1 to 20 question range) are quantities, not codes: they become named constants or configuration, each used by its `CHECK` and its Java check from one constant where both exist. Page indexes, ordinals and counts are data. Document types are rows of `gata_doctypes` and are served from the catalog's `lookups` section, read from the table.

### API

```
GET /api/v1/enums              every catalogued enum, and the lookups
GET /api/v1/enums/{name}       one enum by catalog name; 404 for an unknown name
```

```json
{
  "build": "0.9.0-dev",
  "enums": [
    {
      "name": "stepStatus",
      "description": "Where a run stands on its current step.",
      "columns": ["gata_ingestion_runs.step_status"],
      "values": [
        { "code": "PENDING", "label": "Waiting", "description": "Waiting to be claimed, possibly for a retry.", "order": 1 },
        { "code": "FAILED", "label": "Failed", "description": "Stopped; needs a retrigger.", "order": 4 }
      ]
    },
    {
      "name": "step",
      "values": [
        { "code": "chunk", "label": "Chunking", "description": "Document split into retrieval chunks.", "order": 7,
          "attributes": { "id": 400, "phase": "CHUNKING", "service": null } }
      ]
    }
  ],
  "lookups": { "doctypes": [ { "code": "pdf", "label": "PDF document" } ] }
}
```

- Any authenticated caller may read it: the values describe the API, not a tenant's data.
- The response is built once at startup and served with `ETag` set to a hash of its body and `Cache-Control: max-age=3600`; the UI loads it once. A hash rather than the build version, because development builds keep one version while labels change.
- `order` is the declaration order, which the UI uses for sorting and filter lists.

## 3. Learning concepts

**Learning session.** One attempt to choose extraction profiles for a project. A project has at most one open session.

| Status | Meaning | Next |
|---|---|---|
| `COLLECTING` | Hold active; samples are uploaded and parsed | `ANALYZING` (analyze), `CANCELLED` |
| `ANALYZING` | A job builds groups and proposals | `PROPOSED`, `COLLECTING` on failure (with `error`) |
| `PROPOSED` | Proposals ready for review; analyze may run again | `ANALYZING`, `APPLIED`, `CANCELLED` |
| `APPLIED` | Candidates set, hold cleared, runs released | — |
| `CANCELLED` | Hold cleared; runs released or left held, as asked | — |

The open statuses are `COLLECTING`, `ANALYZING` and `PROPOSED`; while one exists the project is in `LEARNING` mode.

**Sample.** A document of the project whose run has parsing output (`parse_mineru` or `parse_authored` DONE). Each sample has a role, `TRAIN` or `HOLDOUT`, and after analysis a group number or an exclusion reason (`NO_STRUCTURE`, `PARSE_FAILED`, `IMAGE`, `EXCLUDED_BY_USER`). Images have no parsing step and are always excluded.

**Group.** A document family within the samples: documents a single profile should serve. A project with several groups gets several candidate profiles (at most 10, the existing limit).

**Proposal.** A profile YAML for one group, from one method, with its scores on the group's training and holdout documents, the score of the best existing profile on the same documents, and the evidence behind it. Status `PROPOSED`, `ACCEPTED`, `REJECTED`, or `SUPERSEDED` (a later analysis replaced it).

**Evaluator.** The one place that turns a profile and a set of documents into scores, so both generators and the report are measured the same way. It wraps `ProfileScore` and adds the outline checks of section 4.

## 4. Evaluation

Both generators optimize against the evaluator, so its weaknesses become the generated profile's. `ProfileScore` measures how well the lowest-level headings are found and does not see whether the top levels are right (the SG818 appendix volumes score higher with `generic`, which loses the appendix grouping). Three guards:

1. **Holdout.** One third of each group, at least one document, is `HOLDOUT`, chosen by hashing the document id so the split is reproducible. Generators see only `TRAIN`. A group of 3 or fewer documents has no holdout, and its proposals carry the flag `UNVALIDATED`.
2. **Outline agreement.** An independent check of the top levels, from what the document says about itself:
   - *Page labels.* Where the document has chapter-page labels (`6-11`, `K-3`), the chapter the label names should be the chapter the built structure puts that page in. Agreement is the share of labelled pages where the two match.
   - *Table of contents.* MinerU marks contents pages as navigation. Their entries (number, title, page) form a reference outline; agreement is the share of entries found as headings of the same number at the same depth.

   A document with neither gets no agreement value. The report shows agreement next to the score, and a proposal whose agreement is lower than the baseline's by more than `gata.learning.agreement-tolerance` carries the flag `LOWER_AGREEMENT`, whatever its score.
3. **Margin.** A generated proposal is offered only when its holdout score beats the best existing profile by `gata.learning.proposal-margin` (default 0.05); otherwise the report recommends the existing profile and the generated one carries the flag `NOT_BETTER`.

**Benchmark set.** The SG818 volumes and the WNR854T manual, kept as parsed content lists under `claude/learning-benchmark/`, with hand-written reference outlines (top two levels) for four documents: SG818-SZ-MMM-010, -040, -070 and WNR854T. The benchmark reports heading precision and recall against the references for every method; it is what tells whether the score and the agreement checks rank profiles the way a person would.

## 5. Generators

### Deterministic induction (`DETERMINISTIC`)

Induction chooses and parameterizes heading rules from a library of numbering templates; it never writes free-form regular expressions.

1. **Heading candidates.** Every `TITLE` block, and every `PARAGRAPH` block whose start looks numbered, from the training documents.
2. **Shapes.** Each candidate's leading token sequence reduced to a shape: digits `N`, Roman numerals `R`, single capitals `L`, a keyword (`CHAPTER`, `SECTION`, `APPENDIX`, `PART`, `ARTICLE`, `§`, in the case found), and the separators between them. `6-4.1 General.` is `N-N.N T`; `APPENDIX B` is `APPENDIX L`.
3. **Template matching.** Each shape family is matched to a template: keyword + number (`CHAPTER N`), decimal (`N.N.N`), chapter-dash (`N-N.N`), letter-dash (`L-N.`), parenthesized (`(a)`, `(1)`, for legal and specification text). A template is kept when it covers at least `gata.learning.induction.min-support` of the candidates and at least half of its numbers continue their previous sibling.
4. **Parameters per kept template:** depth (fixed for keywords, from the number of parts otherwise, with the offset that best fits the keywords above it), `in: [TITLE]` or `[TITLE, PARAGRAPH]` with `runIn` (when numbered text is found inside paragraphs), letter case, `numberMap` for OCR confusions seen in the data (`0`/`O`), and `bodyTitles` for numbered-looking titles that break the sequence (`6 Click OK`).
5. **Page labels.** A `pageLabels` block when most pages carry chapter-page labels.
6. **Search.** Greedy forward selection: start from `unnumberedTitles: HEADING`, add the rule or parameter change with the largest gain in mean training score, stop when the gain is below 0.005 or after `max-evaluations` builds.
7. **YAML.** Written by `ProfileYamlWriter` with a comment above each rule giving its support, sequence share, and three example headings from the samples. `chunking` is copied from the closest existing profile. The result must pass `ProfileParser`.

### Chat model (`LLM`)

1. **Input:** a condensed profile format reference (the keys, block kinds and template syntax, held in `learning/profile-format.md` on the classpath), the YAML of the best existing profile on the training documents, its diagnostics (empty headings, out-of-sequence numbers, the largest section), the shape statistics of step 2 above, and up to `heading-samples` candidate headings sampled across shapes, each with its block kind, page and whether the baseline found it.
2. **Output:** the profile's `structure` as JSON fields under a response schema the server enforces (each heading rule with its kind, blocks, pattern, depth or depth offset, run-in, heading template and number map, and a reason; body-title patterns with a reason; unnumbered titles; prefix sequence; page labels), and a one-sentence description of the family. Not YAML inside JSON: the schema fixes the keys and the values of every enumerated field, so the model cannot misspell a key or a kind, and only patterns and templates are free text. GATA builds the profile tree from the fields (name, description, and the baseline's `chunking`), and the YAML is written from that tree with each reason as the comment above its rule.
3. **Repair:** `ProfileParser` problems are sent back up to `max-repairs` times. The tree has the paths `ProfileParser` reports (`structure.headings[2].pattern`), so each problem names the rule it is about.
4. **Rounds:** the evaluator's training scores and the headings still missed are sent back for up to `max-rounds` rounds; the best-scoring round is kept.
5. Calls go through `LlmService`, so they share the model server's permits with the pipeline. Each call is the system prompt and one user message (the service keeps no conversation), so a repair or a later round repeats the first message and adds the previous answer and what to fix.
6. An answer cut off at the token limit is asked once more with another seed, as step 600 does. The chat server unavailable stops the generator for the rest of the analysis, with one warning, rather than waiting through its retries on every group.

Recorded per proposal: model, prompt version, rounds, repairs, prompt and output tokens, duration.

## 6. Grouping

1. Each sample is scored with every profile the customer may use, and `SampleFeatures` turns the scores into weighted features: each profile's score, 1 for the best profile (shared on a tie), and 0.5 each for having measurable page labels and contents. Stage 6 adds the numbering templates that cover the sample. Scores alone separate families poorly, because every profile gives most documents a moderate score (a main volume and an appendix are 0.46 apart on scores, 0.63 with the best profile).
2. Samples whose best score is below `no-structure-score` (0.3) and whose best profile finds fewer than `min-headings-per-page` sections per page are excluded as `NO_STRUCTURE` (the SG818 foldout volumes).
3. Samples whose best profile is the same and leads the next by `same-profile-margin` (0.1) are joined first; then the closest groups are joined by average linkage on the weighted Jaccard distance (1 − Σ min / Σ max) while closer than `group-distance` (0.5).
4. A group smaller than `min-group-size` joins its nearest group of the same family (the same usual best profile, the one most of a group's samples score best with) when closer than `small-group-distance` (0.6); otherwise it is kept with the flag `SMALL_GROUP`. Distance alone cannot tell a stray of one family from a lone sample of another: with two profiles a lone appendix is 0.596 from the main volumes, inside the limit.
5. Groups are numbered from 1, the largest first, ties by their first sample.

A person can move a sample to another group (`pin_no`: samples with the same pin are always grouped together, different pins never are, and a pinned sample is never excluded as `NO_STRUCTURE`) or exclude it, and analyze again.

## 7. Configuration

```yaml
gata:
  learning:
    min-samples: 10              # analyze warns below this
    max-samples: 50
    holdout-share: 0.33
    min-group-size: 3
    group-distance: 0.5
    small-group-distance: 0.6
    same-profile-margin: 0.1
    no-structure-score: 0.3
    min-headings-per-page: 0.2
    proposal-margin: 0.05
    agreement-tolerance: 0.1
    default-method: DETERMINISTIC
    induction:
      min-support: 0.02
      max-evaluations: 300
      max-documents: 8
    llm:
      max-rounds: 3
      max-repairs: 2
      heading-samples: 150
      max-tokens: 8192
    fit:
      weak-score: 0.5
      window: 50
      suggest-share: 0.2
      min-documents: 10
```

## 8. Stages

Each stage builds, passes its tests, and leaves the pipeline working.

### Stage 1: the `Step` enum (done)

Three parts, each compiling and passing on its own, because step ids run through some sixty files.

**1a: the enum beside `Steps` (done; new files in `claude/step-enum/`).**

- `CodedValue` (`gata-core`, `net.peaxy.gata.core.catalog`), the interface stage 2 builds the catalog on.
- `Step`, `Phase`, `ModelService` (`net.peaxy.gata.intake.ingestion.step`). `Step` carries id, code, phase, service, label and description; JSON writes the id (`@JsonValue`) and reads an id or a code (delegating `@JsonCreator`); `toString()` is `400 (chunk)`.
- `StepConverters`: `String` and `Integer` to `Step` for MVC and property binding.
- `StepCatalogVerifier`: an `ApplicationRunner` that stops startup when `gata_ingestion_steps` or `gata_first_step()`/`gata_last_step()` differ from the enum.
- `StepHandler.step()`, a default from `stepId()`, so callers can move to `Step` before the handlers do.
- `Steps` stays, documented as the transition alias; `StepTest` checks that its constants equal the enum's ids. The seed's comment names `Step`.

Tests: `StepTest` (declaration order is id order, phases follow the hundreds digit, every lookup round-trips, parsing trims and ignores case and refuses `""`, `999`, `chop`, `-400`, `400.0`; services per step; attributes; JSON writes 400 and reads `400`, `"chunk"`, `"400"`; the enum against the seeded catalog; seeded step lists use known steps only; `Steps` agrees). `StepConvertersTest` (MVC conversion of ids and codes over Spring's default enum factory; a YAML list mixing `300` and `reread_table_pages`). `StepCatalogVerifierTest` (a missing step, an extra step, a changed code, wrong SQL bounds). `StepTest` replaces `StepsTest`.

**1b: the pipeline on `Step`.**

- Handlers implement `Step step()`; `stepId()` is removed from `StepHandler`; `PlaceholderSteps.NoOpStep(Step)`.
- The worker, `StepDecision`, `StepExecutor` (limits keyed by `Step`), `WorkerProperties` (`Map<Step, Integer>`), `StepProgress` and `JdbcStepProgress`, `LlmFailureRepository` and the failure records, and every repository taking a step: `Step` in signatures, `step.id()` only as an SQL parameter, `Step.of` when reading.
- `RunRefreshService.FIRST_AFTER_PARSING = Step.DESCRIBE_IMAGES`; `IngestionSettingsService` validates the hold by enum.
- Messages and step details write `Step.toString()`.
- Record fields that held a step id (`RunStatus.currentStep`, `RunStepResult.step`, the `PipelineStatus` records, `SettingsResponse.holdAfterStep`, `ProjectRefresh.fromStep`) become `Step`. JSON writes a `Step` as its id, so the payloads keep their shape; the `...StepCode` fields become accessors derived from the same `Step` (`@JsonProperty`), so a code can no longer disagree with its id. A file 1b touches therefore also gets its 1c changes: request parameters and bodies typed `Step`, and codes in responses.

Tests: existing handler and worker tests, with the type changed.

**1c: the API on `Step`, and `Steps` removed.**

- Parameters and bodies that take a step are typed `Step` (`fromStep`, `holdAfterStep`, lane steps), so `400` and `chunk` both work; the refresh default becomes `"describe_images"` and `DESCRIBE_IMAGES_TEXT` goes.
- Responses that carry a step add its code: `currentStepCode`, `holdAfterStepCode`, `stepCode` in step logs and results, `fromStepCode` in refresh results.
- `Steps` and `StepTest.agreesWithSteps` are removed; the build fails on any caller left.
- Prose with stale numbers is corrected: `Refresh.java` and `StepProgress.java` (steps 25 and 27 are 300 and 320), `IngestionSettingsService.UpdateRequest` ("a step id between 10 and 100, such as 20"), section 4 of `claude/mineru-content-list-extraction.md` (20 and 30 are 200 and 400).

Tests: controller tests for `?fromStep=chunk` and `?fromStep=400`; a response carrying `currentStepCode`.

### Stage 2: coded values and the enum API

Three parts, like stage 1: the machinery first, then the enums package by package, then the checks made strict.

**2a: the catalog, the API and the verifier (new files in `claude/coded-values/`).**

- `@Catalogued` (`gata-core`, `net.peaxy.gata.core.catalog`) beside `CodedValue`.
- `EnumCatalog` (`net.peaxy.gata.intake.catalog`): scans `net.peaxy.gata` for `@Catalogued` types at startup, nested enums included, and refuses the cases of section 2. Values keep declaration order.
- `CheckConstraintParser`: reads the text of `pg_get_constraintdef`, where Postgres has rewritten every `IN` list as `column = ANY (ARRAY[...])`, and returns each list with its column, string and numeric literals alike. Lists on function results (`num_nulls(a, b) IN (0, 4)`) are not columns and are ignored.
- `CodedValueVerifier` (`ApplicationRunner`, after `StepCatalogVerifier`): a column's value set is the union of its lists, because a constraint may repeat a subset in a condition (the step log outcome check does). Startup fails when a catalogued column's set differs from its enum's codes, when a claimed column has no list, and when a list of strings is on a column no enum claims (the last two are warnings until 2c).
- `EnumCatalogController`: `GET /api/v1/enums` and `/enums/{name}`, `@Unscoped(READ)` because the values describe the API, not a tenant's data; ETag, `Cache-Control` and 304 as in section 2; 404 as a `ProblemDetail`. Lookups: `gata_doctypes`, read once.
- `Step`, `Phase` and `ModelService` are catalogued.

Tests: `EnumCatalogTest` (a non-enum refused, an enum without `CodedValue` refused, duplicate names and codes refused, an empty label refused, declaration order kept); `CheckConstraintParserTest` (simple lists, the step log outcome check, integer lists, lists inside function arguments ignored); `CodedValueVerifierTest` against stubbed constraints (a value missing from the enum, an extra enum value, an unclaimed column and a claimed column without a list as warnings, then as failures when strict); `EnumCatalogControllerTest` (the shape, 404, `If-None-Match` answered with 304). Against Postgres: the verifier passes on a fresh dev database.

**2b: the inventory**, in batches by package (ingestion and worker; enrichment and extraction; chunking, context and questions; embedding, search and releases; sources, security and exports). Per batch: confirm each row of section 2 against the code; make existing enums implement `CodedValue` with labels and descriptions and annotate them `@Catalogued` with their columns; add the missing enums; replace string literals of those values in Java with the constants. Each batch lowers the verifier's warnings.

Batch 1, ingestion and worker:

| Enum | Catalog name | Columns |
|---|---|---|
| `StepStatus` | `stepStatus` | `gata_ingestion_runs.step_status` |
| `AttemptStatus` (new) | `attemptStatus` | `gata_ingestion_step_log.status` |
| `AttemptOutcome` | `attemptOutcome` | `gata_ingestion_step_log.outcome` |
| `RunStepResult.Status` | `stepResultStatus` | `gata_run_step_results.status` |
| `Refresh.Mode` | `refreshMode` | `gata_ingestion_runs.refresh_mode` |
| `DocumentStatus`, `RetireReason` | `documentStatus`, `retireReason` | `gata_documents.status`, `gata_documents.retired_reason` |
| `UploadAction`, `PipelineStatus.State`, `PipelineStatus.StepPhase`, `Completeness` | `uploadAction`, `runState`, `stepPhase`, `completeness` | API only |

- `AttemptStatus` replaces the strings `"RUNNING"`, `"DONE"`, `"FAILED"` written to and read from the step log; `AttemptOutcome.status()` returns it.
- `Refresh.Mode` loses `NONE`, which no column holds: a run never refreshed has a NULL `refresh_mode`, and `Refresh.NONE` becomes a refresh with no mode. A request parameter of `NONE` is then refused by binding (400), as any unknown value is.

Batch 2, enrichment, extraction and failed calls:

| Enum | Catalog name | Columns |
|---|---|---|
| `ImageRepository.Status` | `imageStatus` | `gata_images.status` |
| `ImageOutcome.SkipReason` | `imageSkipReason` | `gata_images.skip_reason` |
| `ImageKind` | `imageKind` | `gata_images.kind` |
| table page reason, read method, status (step 310) | `tablePageReason`, `tableReadMethod`, `tablePageStatus` | `gata_table_extractions.reason`, `.method`, `.status` |
| `TableCategory` | `tableCategory` | `gata_tables.category` |
| `TableRepository.Status`, `TableRepository.SkipReason` | `descriptionStatus`, `tableSkipReason` | `gata_tables.description_status`, `.skip_reason` |
| table kind (the describer's) | `tableKind` | `gata_tables.kind` |
| `TableIssueType` (new) | `tableIssueType` | none: `gata_tables.issues[].type` is JSON |
| `ItemRef.Type`, `FailedCall.Kind` | `failureItemType`, `failureKind` | `gata_llm_failures.item_type`, `.kind` |

- The four columns without a `CHECK` (`gata_images.kind`, `gata_images.skip_reason`, `gata_tables.kind`, `gata_tables.skip_reason`) get one in `V1_11__coded_value_checks.sql`, since the batch already touches their enums. It drops each constraint if it exists before adding it, so it can run again. 2c keeps only the switch to strict.
- Delivered in two parts: images and failed calls (enums, `ImageRepository`, `LlmFailureRepository`), then tables with `V1_11`. Step 310's reason is `ReextractionTargets.Reason`, its method and status are nested in `TableExtractionRepository`, and the table kind is `TableDescription.Kind`.
- `TableIssueType` constants follow Java style (`COLUMN_MISMATCH`) with the stored code (`"ColumnMismatch"`) as a field; `TableIssueType.of` is an exhaustive switch over the sealed `TableIssue`, and `TableRepository.issue` writes its code.
- The classification preview's `TableCandidate.Source`, `TableCandidate.PartStatus`, `PartProbe.TextLayer` and `PartProbe.Orientation` are API-only values not yet in the inventory; they are catalogued with the API-only enums in 2c.
- `TableIssueType` lists the subtypes of the sealed `NormalizedTable.TableIssue`, whose simple names are the stored `type`; a test checks the two agree.
- `rotation` stays a number: degrees are a quantity from a fixed set, not a code, and its `CHECK` of integers is outside the verifier's scope.

Batch 3, chunking, context lines and questions:

| Enum | Catalog name | Columns |
|---|---|---|
| `ChunkKind` | `chunkKind` | `gata_chunks.kind` |
| `SectionKind` | `sectionKind` | `gata_sections.kind` |
| `ReferenceFinder.Kind` | `referenceKind` | `gata_chunk_references.kind` |
| `SplitWord.Decision`, `SplitWord.Rule` | `splitDecision`, `splitRule` | `gata_run_split_words.decision`, `.rule` |
| `SplitWordDecision` (new: JOIN, KEEP) | `projectSplitDecision` | `gata_split_word_decisions.decision` |
| `SplitWordDecisionRepository.Source` | `decisionSource` | `gata_split_word_decisions.source` |
| `GenerationStatus` (new: DONE, FAILED) | `generationStatus` | `gata_chunk_contexts.status`, `gata_chunk_question_sets.status` |

- Every column already has its `CHECK`; no migration.
- A project's decision holds JOIN or KEEP only, while a run's form may also be UNDECIDED, so the project's decision gets its own enum (`extraction.structure.SplitWordDecision`), as `AttemptStatus` did in batch 1. The repository, `SplitWordDecisionService` and the reviewer's `PUT` take it, so UNDECIDED can no longer reach the decisions table. `SplitWordDecisionRepository.forDocument` converts it with `decision()`, so `TextRepair`, `StructureBuilder` and step 400 keep their `SplitWord.Decision` map.
- `GenerationStatus` (`chunking`) replaces the strings `"DONE"` and `"FAILED"` in step 500 and step 600: `ChunkContextStepHandler`, `ContextPlan.Stored`, `ChunkContextRepository`, `QuestionPlan.StoredSet` (with a `done()` accessor) and `QuestionRepository`.
- Delivered in two parts: kinds, references and the decision source first; then split words, the project's decision and the generation status, which need `SplitWord`, `SectionRows`, the step 500 and 600 repositories and plans, and the split-word decision service and controller.
- `ChunkKind` is also a release-format value (chunk.schema.json). Whether it moves to `gata-core` with the other release-format enums is decided in batch 4.

Batch 4, embedding, search and releases:

| Enum | Catalog name | Columns |
|---|---|---|
| `EmbeddingSpace.SpaceStatus` | `spaceStatus` | `gata_embedding_spaces.status` |
| `EmbeddingSpec.Pooling` (gata-core) | `pooling` | `gata_embedding_spaces.pooling` |
| `EmbeddingSpec.Distance` (gata-core) | `distance` | `gata_embedding_spaces.distance` |
| `EmbeddingSpace.IndexPrecision` (codes `halfvec`, `vector`) | `indexPrecision` | `gata_embedding_spaces.index_precision` |
| `EmbeddingSpace.Variant` | `vectorVariant` | `gata_chunk_embeddings.variant` |
| `Canary.Role` (gata-core) | `canaryRole` | `gata_embedding_canaries.role` |
| `CheckContext` | `checkContext` | `gata_embedding_checks.context` |
| `Channel` (gata-core `release`) | `releaseChannel` | `gata_releases.channel` |
| `ReleaseStatus` (new, `intake.release`) | `releaseStatus` | `gata_releases.status` |
| `ExclusionReason` (gata-core `release`) | `releaseExclusionReason` | `gata_release_documents.exclusion_reason` |
| `FeedbackImportService.Arrival` | `feedbackArrival` | `gata_feedback_imports.arrived_via` |
| `SearchMode` (gata-core `search`) | `searchMode` | none: API, the manifest's evaluation baseline, feedback records |

- Every column has its `CHECK`; no migration. `distance`, `index_precision` and `variant` are written as equalities rather than `IN` lists (`distance = 'COSINE'`, `(variant = 'CONTENT' AND ...) OR (variant = 'QUESTION' AND ...)`), so `CheckConstraintParser` also reads `column = 'literal'` as a one-value list, and the verifier's union of a column's lists gives the whole set. An equality inside a condition gives a subset, which the union absorbs; `<>`, `<=`, `>=` and `NOT IN` give nothing. `gata_export_jobs.scope` (batch 5) is written the same way.
- Enums of the release format stay where they are declared when that is `gata-core` (`Pooling`, `Distance`, `Canary.Role`); the catalog scan covers `gata-core`. Whether `ChunkKind` and the release enums move to `gata-core` is decided from the types `net.peaxy.gata.core.release` already uses for chunk kind, channel and exclusion reason: one enum per value set, in the module GATA-CHAT can see.
- `ReleaseStatus` replaces the status strings of `ReleaseRow` and `ReleaseRepository.transition`; it stays in `gata-intake`, because the package format has no status. `IndexPrecision`'s code is its SQL type name (`halfvec`), as stored; the other enums' codes are their constant names.
- `gata-core` declares its own `release.ChunkKind` (the type of `ChunkRecord.kind`) with the same five values as `intake.chunking.ChunkKind`. One set of values gets one enum, in the module GATA-CHAT can see: the intake copy goes, and its users import `net.peaxy.gata.core.release.ChunkKind`, catalogued as `chunkKind` for `gata_chunks.kind`.
- Delivered in three parts: the parser and its tests; the embedding, channel, search-mode, release-status and feedback enums with their repositories; then `ExclusionReason` and the `ChunkKind` merge.

Batch 5, sources, security and exports:

| Enum | Catalog name | Columns |
|---|---|---|
| `SourceType` | `sourceType` | `gata_sources.type` |
| `SyncTrigger`, `SyncStatus` | `syncTrigger`, `syncStatus` | `gata_source_syncs.trigger`, `.status` |
| `KeyScope`, `Level` | `keyScope`, `accessLevel` | `gata_api_keys.scope`, `.access_level` |
| `keys.RevokeReason` | `revokeReason` | `gata_api_keys.revoke_reason` |
| `KeyEvent` | `keyEvent` | `gata_api_key_events.event` |
| `ExportScope`, `ExportStatus` (new, `intake.export`) | `exportScope`, `exportStatus` | `gata_export_jobs.scope`, `.status` |

- Every column has its `CHECK`; no migration. `gata_export_jobs.scope` is written as equalities, which the parser reads as one-value lists.
- No Java writes `gata_export_jobs` yet. Its two enums are declared with the table so the verifier covers the columns, and the export service uses them when it is written.
- `SourceRepository`, `ApiKeyRepository` and `ApiKeyAdminRepository` write `code()`. `KeyEvent` keeps `throttled()`, `KeyScope` and `Level` keep `covers()`, and `SourceType` keeps `pulled()`.
- `KeyState` is derived, never stored; it is catalogued with the API-only enums in 2c.

**2c: the API-only enums, then strict.** Three parts.

Part 1, profiles and settings:

| Enum | Catalog name |
|---|---|
| `common.ProfileScope` (new) | `profileScope` |
| `QuestionProfileService.Source` | `questionProfileSource` |
| `ExtractionProfileResolver.Source` | `profileSource` |
| `IngestionSettingsService.ProfileSelection` | `profileSelection` |
| `QuestionSettings.Layer` | `questionSettingsLayer` |
| `ExtractionProfile.Source`, `.UnnumberedTitles`, `.Exclusion` | `blockKind`, `unnumberedTitles`, `chunkExclusion` |
| `AdmonitionKind` | `admonitionKind` |

- The extraction and question profile services each declared a `Scope` of BUILTIN and CUSTOMER. One set of values gets one enum: `common.ProfileScope`, with `of(builtin)`, used by both `ProfileSummary` records. JSON is unchanged.
- The heading kinds of a profile are `SectionKind`, already catalogued as `sectionKind`.

Part 2, table preview, keys and metrics:

| Enum | Catalog name |
|---|---|
| `TableCandidate.Source`, `TableCandidate.PartStatus` | `tableCandidateSource`, `tablePartStatus` |
| `PartProbe.TextLayer`, `PartProbe.Orientation` | `textLayer`, `textOrientation` |
| `keys.KeyState` | `keyState` |
| `Metrics.Bucket`, `.FailureSource`, `.SlowSort`, `.RunOutcome` | `metricsBucket`, `failureSource`, `slowSort`, `runOutcome` |

- `Metrics.Bucket` keeps `sqlUnit()` from the constant name, so the codes and the `date_trunc` units stay the same word.

Part 3, strict: `CodedValueVerifier.STRICT` and the warnings go. `check` returns the list of failures, and an unclaimed list of strings or a claimed column without a list fails startup like a mismatch. Switched on after a start logged 74 enums, 50 columns and no warnings. `CodedValueVerifierTest` covers each failure, and a list of numbers on an unclaimed column passing. Section 2's inventory table records the final catalog.

### Stage 3: evaluator and benchmark

- `OutlineAgreement` (`extraction.profile`), from a built `StructuredDocument` alone, so it does not depend on the profile tested:
  - *Page labels*: a label matching `<key>-<page>` with a one-letter or numeric key ("6-11", "K-3"; not "FP-3") is checked against the top-level section the page's first content is in; that section's key is the first part of its number, or of the number after CHAPTER/APPENDIX/SECTION/PART in its title.
  - *Contents*: each navigation line that starts with a number ("6-4.3 …") or a keyword and a number ("CHAPTER 6 …") is an entry; it is found when a section has that number, and a keyword entry only at the top level. Repeated entries count once.
  - A measure needs at least 3 pages or entries, else it is null. `overall()` is the mean of the measures present; `numberOf(Section)` is shared with the benchmark.
- `ProfileEvaluation` carries the agreement beside the score, so recommendations, the resolver, previews and learning score through one path. `ProfileRecommendationService` adds `pageLabelAgreement` and `contentsAgreement` per document and as means per profile (null when not measurable, never 0), and the preview returns the `OutlineAgreement`.
- `ProfileEvaluator` (`learning.extraction`): pure; takes samples with their content lists already loaded, returns each document's score, agreement and build time, and the means (documents count equally; agreement means over the documents that have the measure). Stage 5 loads the lists once per analysis through `ContentLists` and passes them in.
- `BenchmarkRunner` (test scope, `learning.extraction`): reads a folder (default `claude/learning-benchmark`) of `<name>.json` (MinerU 4 `structured_content.json`) or `<name>_content_list_v2.json`, optional `<name>.outline.yaml` reference outlines (`{number, title, depth}` for depths 1 and 2), and optional `profiles/*.yaml`; prints per profile and document the score, sections, both agreements, precision and recall against the reference (matched on depth and number, or title), and milliseconds per build.
- If 300 evaluations on 15 documents take more than five minutes, cache the parsed blocks per document and build only the changed rule's effect before stage 6 starts.

Tests: `OutlineAgreementTest` (labels in their chapter, a page left in the wrong chapter, a subsection page counting for its chapter, an appendix known by its title, foldout labels ignored, no labels; contents entries found and missed, a keyword entry nested too deep not found, repeated entries, short contents, line parsing, `overall`, `numberOf`); `ProfileEvaluatorTest` (the same score and agreement as `ProfileEvaluation` alone, documents counting equally, no agreement without evidence). Benchmark: `mil-std` and `generic` on the set, as the baseline every later stage is compared with.

### Stage 4: sessions and LEARNING mode

**Schema** (a new migration after the last one, not an edit of `V1_04`):

- `gata_learning_sessions (id, project_id, kind, status, method, error, report JSONB, created, updated, analyzed_at, closed_at)`. `kind` is `EXTRACTION_PROFILE` (other kinds later); `gata_learning_sessions_open_uk`, a unique partial index on `project_id` where the status is open.
- `gata_learning_samples (session_id, document_id, run_id, role, group_no, excluded_reason, added)`, primary key `(session_id, document_id)`.
- Checks on every status, role, method and reason; comments on the tables and every column. The learning enums are `@Catalogued` with their columns, so the verifier covers them from the start.
- `v_gata_learning_sessions` in `R__views.sql`: session, project, status, samples held, parsing, failed, excluded.

**Code** (`net.peaxy.gata.intake.learning`):

- `LearningSessionService`:
  - `start(projectId, method)` refuses a second open session, sets the project's hold to `Step.PARSE_AUTHORED`, and opens the session in `COLLECTING`.
  - Upload: `IngestionService` adds every document uploaded to a project in `COLLECTING` as a sample.
  - `addSamples(documentIds)` takes parsed documents of the project; `excludeSample`.
  - `cancel(release)` and `apply(candidateProfileIds, release)` set the candidates and clear the hold in one transaction, then release with the existing `releaseProject`.
- `IngestionSettingsService.update` refuses to change the hold point while a session is open (409), so the session is its only owner.
- `GET /projects/{id}/ingestion` and the settings response add `mode` and `learningSessionId`.
- `LearningException`: sealed (`NotFound`, `Conflict`, `NotReady`, `Invalid`), with a handler giving `ProblemDetail`s.

**API:**

```
POST   /api/v1/projects/{projectId}/learning-sessions                {"method": "DETERMINISTIC"}   201
GET    /api/v1/projects/{projectId}/learning-sessions                newest first
GET    /api/v1/learning-sessions/{sessionId}                         status, samples by state, groups, proposals
POST   /api/v1/learning-sessions/{sessionId}/samples                 {"documentIds": [...]}
DELETE /api/v1/learning-sessions/{sessionId}/samples/{documentId}    excluded, kept in the record
POST   /api/v1/learning-sessions/{sessionId}/cancel?release=true
POST   /api/v1/learning-sessions/{sessionId}/apply                   {"candidateProfileIds": [...]}
```

At this stage, `apply` takes existing profile ids, so the session already replaces the manual hold workflow.

Delivered in two parts.

**4a: schema, enums, repository, exceptions.**

| File | Content |
|---|---|
| `V1_12__learning_sessions.sql` | Both tables, `gata_learning_sessions_open_uk`, checks and comments; `IF NOT EXISTS` and `CREATE OR REPLACE TRIGGER`, so it runs twice |
| `LearningSessionKind`, `LearningStatus` (`open()`), `ProposalMethod`, `SampleRole`, `SampleExclusion` | Catalogued with their columns |
| `SampleState`, `ProjectMode` | Catalogued, API only |
| `LearningSession`, `LearningSample` | Row records; the report is read on its own in stage 5 |
| `LearningSessionRepository` | `insertOpen` (`ON CONFLICT` on the open index, so two starts cannot both win), `find`, `lock`, `findOpen`, `list`, `transition` (stamps `closed_at` on close), `addSample` (newest run; an image excluded as `IMAGE` at once), `samples` (state derived from the run), `exclude`, `notInProject` |
| `LearningException`, `LearningExceptionHandler` | `NotFound` 404, `Conflict` 409, `NotReady` 409, `Invalid` 400 |

- A sample's state is derived when read: `EXCLUDED` with a reason; `FAILED` when its run is gone or failed before parsing finished; `PARSED` once `parse_mineru` or `parse_authored` is done; `WAITING` otherwise. Step ids are bound from `Step`.
- Checked against Postgres 16 with stubbed parents: the migration twice, a second open session refused and one allowed after cancel, a sample added twice kept once, the four states, the closed, role and grouped checks. The parser reads the five new columns as exactly their enums' codes, so startup logs 81 enums and 55 columns.

**4b: service, API, upload and settings.**

| File | Change |
|---|---|
| `LearningSessionService` | `start` (hold set to `parse_authored`; the open index refuses a second session), `list`, `get`, `addSamples`, `excludeSample`, `cancel(release)`, `apply(candidateProfileIds)`; changes lock the session row first |
| `LearningSessionController` | The seven endpoints above; project endpoints use `PROJECT` access, session endpoints `LEARNING_SESSION` |
| `ResourceType`, `JdbcTenantResolver` | `LEARNING_SESSION`, owned through `gata_learning_sessions.project_id`; `TenantResolverTest` runs its query with every other type. Every type declares its label and its API collection (`learning-sessions`) together; `AccessRegistryTest` checks `@Access` handlers against `ResourceType.collection()` and that no two types share a collection |
| `R__views.sql` | `v_gata_learning_sessions`: one row per session with the counts of waiting, parsed, failed and excluded samples, by the same rule as the repository; the parsing steps are found by code |
| `LearningSessionRepository` | `addSample(sessionId, documentId, include)` is an upsert: a sample again points at the newest run and loses its group and role; `include` ends a person's exclusion |
| `IngestionService` | `newRun` makes the document a sample of the project's open session, in the registering transaction; an upload keeps a person's exclusion |
| `IngestionSettingsService` | `SettingsResponse` adds `mode` and `learningSessionId` (so `GET /projects/{id}/ingestion` has them too); `update` refuses a hold change while a session is open (409), candidates may still change; `releaseProject` refuses `clearHold=true` while one is open; `checkedCandidates` is shared with `apply`; `MAX_CANDIDATES` is public |

- Samples are added while the session is open, in any open status: uploads during `PROPOSED` are analyzed by the next analysis.
- `apply` needs at least one profile at this stage; stage 8 lets it use the accepted proposals instead. It is refused while `ANALYZING` (`NotReady`).
- `cancel` with `release=false` clears the hold and leaves held runs held; `POST /projects/{id}/ingestion/release` releases them later.

Tests: `LearningSessionServiceTest` (start sets the hold and defaults to `DETERMINISTIC`; a second session refused without touching the hold; samples added once, a foreign document refused; exclusion of a non-sample; counts by state; apply sets candidates, clears the hold and releases; apply refused when empty and while analyzing; cancel with and without release; a closed session refuses every change; unknown session). `IngestionSettingsLearningTest` (mode and session id in the response; the hold refused while a session is open, candidates allowed; release with `clearHold` refused, without allowed). The upsert was run against Postgres: a regrouped sample reset, an upload keeping a person's exclusion while moving to the new run, a person's add ending it.

The view was run against Postgres with a sample in each state and an empty cancelled session.

Tests: `LearningSessionServiceTest` (a second open session refused; the hold set at start and cleared at apply and cancel; a sample uploaded while collecting; an image excluded; the hold refused in a settings PUT while a session is open). SQL against Postgres: the open-session index and checks.

### Stage 5: analysis job, grouping, and existing-profile proposals

Delivered in two parts.

**5a: schema, settings and the pure algorithms.**

| File | Content |
|---|---|
| `V1_13__learning_proposals.sql` | Sessions gain `analysis_no`, `locked_by`, `lease_expires_at` (a lease only while `ANALYZING`); samples gain `pin_no`; `gata_learning_proposals` with checks and comments. Idempotent |
| `ProposalGenerator`, `ProposalStatus`, `ProposalFlag` | Catalogued; `ProposalFlag` without a column |
| `LearningProperties`, `LearningConfig` | `gata.learning.*` as in section 7, with the job's poll, lease and heartbeat; refuses a heartbeat over half the lease and a small-group distance below the group distance |
| `application.yaml` | The `gata.learning` section |
| `SampleFeatures` | Scores to features, best profile and its lead |
| `SampleGrouper` | Section 6, pure and deterministic |
| `HoldoutSplit` | Section 4: a third of a group of 4 or more, at least one, by SHA-256 of the document id; none for 3 or fewer |
| `ExistingProposal` | The best existing profile per group by mean TRAIN score (ties keep the resolver's order), with holdout score, agreement, flags and the full ranking |

Tests: `SampleFeaturesTest`, `SampleGrouperTest` (two families split, no structure excluded, many headings kept, a small group joining its family, a distant one flagged, clear best profile, close call, pins together and apart, a pinned foldout kept, determinism, the distance, bad input), `HoldoutSplitTest`, `ExistingProposalTest`. All 25 ran here against a JUnit stand-in; the migration ran twice against Postgres 16, every new check refused a bad row, and the verifier reads the two new columns as exactly their enums.

**Schema:** `gata_learning_proposals (id, session_id, analysis_no, group_no, generator, status, source, definition JSONB, sha256, baseline_profile_id, train_score, holdout_score, baseline_train_score, baseline_holdout_score, agreement, baseline_agreement, flags TEXT[], evidence JSONB, generator_version, model, prompt_version, prompt_tokens, output_tokens, duration_ms, accepted_profile_id, created)`, with checks and comments.

**5b: the job and the API.**

| File | Content |
|---|---|
| `LearningAnalyzer` | Loads each parsed sample's content list once, scores it with every visible profile in the resolver's order, keeps only the scores; `assemble` (pure) groups, splits, chooses the EXISTING proposal per group, and writes the report and evidence. Samples still parsing are listed, failed or missing output is `PARSE_FAILED`, samples beyond `max-samples` are left out with a warning |
| `LearningJobRunner` | A virtual-thread poller like `SourceScheduler`: claims one ANALYZING session with a lease (worker id plus a suffix of its own), renews it after each document, and stores the result in one transaction guarded by `lockOwned` (still this instance's, still this analysis). A lost lease drops the results; a failure returns the session to COLLECTING with the error (at most 2,000 characters), keeping the last report |
| `LearningReport` | The report stored on the session and the evidence stored on proposals |
| `LearningSessionRepository` | Claim, heartbeat, `lockOwned`, finish and fail; `requestAnalysis` (numbers the analysis); clearing and writing groups, roles and exclusions without touching a person's exclusion; pins; proposals; `transition` also ends the lease, so a cancel during analysis stops it |
| `LearningSessionService` | `analyze` (two parsed samples needed; the session's method unless the request names one), `moveSample` (pins), `report`; the default method comes from `gata.learning.default-method` |
| `LearningSessionController` | `POST /learning-sessions/{id}/analyze` (202), `GET /learning-sessions/{id}/report`, `PUT /learning-sessions/{id}/samples/{documentId}` `{"groupNo": 2}` |
| `LearningSample` | Adds `pinNo` |
| `SampleGrouper` | A small group joins only a group of the same family |
| `ExtractionProfileResolver` | `ordered` is public, so the analysis ranks profiles in the resolver's order |

- A move pins the sample with its new group: the group's pin if one of its samples has one, else a new pin that the group's unpinned samples take too, so the group holds together around the sample. A number no group has starts a group of the sample's own; `null` removes the pin. Moves are refused while an analysis runs.
- The EXISTING proposals are made whatever the method; the generators of stages 6 and 7 add theirs beside them.

Tests: `LearningAnalyzerTest` (two families with their profiles and holdout, a foldout and a failed sample excluded with the others listed, a small group flagged and warned about, pins, the candidate's features), `LearningJobRunnerTest` (stored in order, a changed session left alone, a lost lease, a failure and a long error), `LearningSessionServiceTest` (analysis rules, moves and pins, the report read back from stored JSON), `SampleGrouperTest` (a small group of another family kept even when near). The 32 plain JUnit tests ran here against a stand-in; the job's SQL ran against Postgres 16 through a claim, a takeover after an expired lease, storing, superseding, failing and cancelling.

**Code:**

- `POST /learning-sessions/{id}/analyze` (`{"method": "BOTH"}` optional): 202, status `ANALYZING`. Refused when fewer than two samples are parsed; warns below `min-samples`. Samples still parsing are left out and listed.
- `LearningJobRunner`: claims sessions in `ANALYZING` with `FOR UPDATE SKIP LOCKED` and a lease, like the worker, so one instance runs a session and a crash resumes it. On failure the session returns to `COLLECTING` with `error`.
- `SampleGrouper` (section 6), `HoldoutSplit` (section 4).
- `EXISTING` proposals per group from the evaluator. Earlier proposals of the session become `SUPERSEDED`.
- `GET /learning-sessions/{id}/report`: per group, its documents and exclusions, and per method the training, holdout and baseline scores, agreement, flags, rule count, duration and tokens.
- `PUT /learning-sessions/{id}/samples/{documentId}` `{"groupNo": 2}` moves a sample before analyzing again.

Tests: `SampleGrouperTest` (synthetic signatures: two families split, a no-structure document excluded, a small group merged); `HoldoutSplitTest` (the same split twice, one holdout per group, none for a group of 3). Benchmark: groups on the SG818 set are main volumes, appendices, foldouts excluded, and WNR854T alone or with the appendices.

### Stage 6: deterministic induction

Package `net.peaxy.gata.intake.learning.induction`. Induction never writes a free-form regular expression: every rule comes from a template whose pattern text is fixed in code and vetted against `ProfileParser`, and the data only chooses which templates to use and their parameters. Each candidate profile is built as the same YAML tree that is finally written, parsed with `ProfileParser.parse`, and scored with `new PatternConventions(profile)`, so the profile scored is exactly the profile proposed.

Delivered in three parts.

**6a: candidates, shapes and templates (pure).**

- `HeadingCandidate (documentId, text, source TITLE|PARAGRAPH, pageIdx)`: every title block, and every paragraph whose first characters look numbered, from `RichText.plain()` (first 120 characters). `HeadingCandidates.of(documentId, ContentList)` collects them in document order.
- `HeadingShape`: the leading tokens of a candidate. A keyword (`CHAPTER`, `SECTION`, `APPENDIX`, `PART`, `ARTICLE`) with its case (`UPPER`, `TITLE`, `LOWER`); number tokens `N` (1 to 3 digits), `R` (a Roman numeral of two or more of `IVXLC`, or one after `SECTION`, `PART` or `ARTICLE`), `L` (one capital), `l` (one lower-case letter); the separators `-`, `.` and enclosing `( )`; and what follows (`T` text starting with a capital, `t` lower case, nothing). `6-4.1 General.` is `N-N.N T`; `APPENDIX B` is `APPENDIX L`; `(a) Remove` is `(l) T`. A keyword glued to its title by OCR (`SECTION IIGROUP ASSEMBLY`) still yields `SECTION R`.
- `NumberingTemplate` (sealed, one record per template): `KeywordNumber(keyword, numbers, printed case or null for any, zeroAsO)`, `Decimal(minParts, maxParts)`, `ChapterDash(maxParts)`, `LetterDash(maxParts)`, `Parenthesized(letters)`. Each knows the shapes it covers, the sequence key of a match (`[6, 4, 1]` for `6-4.1`; letters by alphabet position, Roman numerals by value), and builds its heading rule as a YAML map from two search parameters: whether it also applies to paragraphs as a run-in heading, and its `depth` or `depthOffset`. Keyword case, number kinds and the `0`/`O` map are fixed when the inducer creates the template. The pattern texts follow the built-in profiles (`mil-std`'s chapter-dash and letter-dash rules, `generic`'s decimal rule); `probes()` gives every kind once with the widest parameters.
- `SequenceShare`: of a template's matches in document order, the share whose number continues its previous sibling with the same prefix (4.2 after 4.1, B after A, 7 after 6), counted per document; children between siblings do not interrupt them, and a number starting again at its first value (1, "a") continues too, since the candidates do not know the parent it restarts under (clauses (a), (b) under each article). Vendor steps ("6 Click OK", "1 Select", "6 Click OK", "2 Enter") still score 1 in 3.

Tests: `HeadingShapeTest` (each shape above, case, OCR glue, Roman against a single capital, text that is not a heading); `NumberingTemplateTest` (every template's rule through `ProfileParser` and `PatternConventions`: the heading, number, depth and run-in it gives, what it refuses, sequence keys, bad parameters); `SequenceShareTest`; `HeadingCandidatesTest`. Shape, sequence and candidate tests ran here (14); every generated pattern was compiled with DOTALL and checked for the groups `ProfileParser` requires and the matches the test expects (111 checks), including a run-in heading whose body continues on the next line.

**6b: inducing rules, and the YAML writer.**

- `RuleInducer` (section 5, steps 3 to 5): groups the training candidates by template; keeps a template when it covers at least `induction.min-support` of the candidates and its sequence share is at least 0.5. Per kept template: `in: [TITLE, PARAGRAPH]` with `runIn` when at least 20% of its matches are paragraphs, else `[TITLE]`; keyword case from the matches (one case, or case-insensitive when mixed); `numberMap: {'0': 'O'}` when a letter-numbered keyword is also seen with `0`; `depthOffset` choices fitted to the keywords kept (chapter-dash and letter-dash 1 without a SECTION rule, 2 with one; decimal 0 or 1). Titles shaped as a bare number (`6 Click OK`) whose sequence share is below 0.5 become the `bodyTitles` pattern `'^\d{1,2}\.?\s+\S'`. A `pageLabels` block (`mil-std`'s) is offered when most training samples have measurable page labels. Each option carries its support, sequence share and three example headings.
- `ProfileDraft`: name, description, rules in order, bodyTitles, unnumberedTitles, `numbering.prefixSequence`, pageLabels, chunking; `tree()` gives the YAML tree.
- `ProfileYamlWriter`: writes a draft as YAML with a comment above each rule (support, sequence share, examples); patterns single-quoted. `chunking` is copied from the closest existing profile's YAML.

Built as planned, with these specifics:

- `RuleOption (template, paragraphs, depths, matches, support, sequenceShare, paragraphShare, examples)`; `depths` lists the choices worth trying, the suggested one first: a keyword its fixed depth, a dash scheme `[2, 1]` under a SECTION keyword and `[1, 2]` otherwise, decimal offsets `[0, 1]`, clauses `[3, 2, 4]`.
- `RuleInducer.induce(candidates, minSupport, pageLabelShare)` returns the kept options in profile order, the `bodyTitles` and `pageLabels` options, whether `prefixSequence` is worth trying (a dash scheme was kept), and every template left out with its reason. A decimal scheme's single numbers are headings when they count up, otherwise the rule starts at two parts and bare-number titles become `bodyTitles`. The `pageLabels` headings follow the keyword's printed case.
- `ProfileDraft`: immutable, rules kept in profile order (chapter, appendix, part, article, section, chapter-dash, letter-dash, decimal, clauses) whatever order they are added in; `withRule` replaces the rule of the same option; `start` is a draft with no rules and `unnumberedTitles: HEADING`.
- `ProfileYamlWriter.write(draft, header)`: two comment lines above each rule ("paragraph: 6 candidates (35%), 100% counting up, 100% in paragraphs" and three examples; a keyword seen once per document says "no repeated level to count"), one above `bodyTitles`; every string single-quoted with quotes doubled, short lists and `numberMap` on one line, `headings: []` for a draft without rules.

Tests: `RuleInducerTest` (a chapter-dash manual with SECTION and a lettered appendix, a decimal manual, vendor steps to `bodyTitles`, legal clauses, the `0`/`O` map, mixed case, dropped templates with their reasons, page labels in both cases, examples); `ProfileYamlWriterTest` (reads back to the draft's tree with `YAMLMapper`; through `ProfileParser` and `PatternConventions`; the comments, layout and quoting; an empty draft; rule order and replacement; scalars). The inducer, sequence and 6a tests ran here (24); the writer's output for a full draft, a draft with `numberMap` and an empty draft was read back by a YAML parser and equalled each tree.

**6c: search, generator, and the analysis.**

| File | Content |
|---|---|
| `GreedyProfileSearch` | Step 6. From the draft with no rules, each round tries every open move in a fixed order (add a kept rule with its suggested parameters; switch a chosen rule between titles only and run-in; another of its depths; add `bodyTitles` or `pageLabels`; `prefixSequence: true`; `unnumberedTitles` HEADING or BODY) and keeps the largest gain; ties keep the move tried first. Stops when no gain reaches 0.005, or at `induction.max-evaluations`, reported as `exhausted`. A draft is scored once, keyed by its tree; the heartbeat runs before every evaluation |
| `ProfileGenerator` | The interface both generators implement: `kind()`, `version()`, `generate(request, heartbeat)` returning an optional `GeneratedProfile` (name, YAML, tree, search score, how it was found). The request carries the training documents with their content lists and page-label evidence, the baseline's `chunking`, and the baseline's name |
| `InductionGenerator` | Candidates, `RuleInducer`, the search and `ProfileYamlWriter`; version `induction-1`. Empty when the best draft has no rule. The profile is named `induced-<first 8 of the session id>-g<group>`, and its YAML starts with where it came from and its mean score on the search samples |
| `ProfileScoring` | The one scoring path for generated profiles: a tree through `ProfileParser` and `PatternConventions`, each document through `ProfileEvaluation` |
| `GeneratedProposal` | Pure: a generated profile's scores on every sample of its group, compared with the EXISTING proposal. `NOT_BETTER` below the baseline plus `proposal-margin` (holdout, else training); `LOWER_AGREEMENT` below the baseline's agreement by more than `agreement-tolerance`, or none where the baseline had one; `UNVALIDATED`, `SMALL_GROUP` |
| `LearningAnalyzer` | After grouping, for each generator the method asks for (`DETERMINISTIC`, `LLM`, or both) and each group: gives the generator up to `induction.max-documents` TRAIN samples chosen by the holdout's hash, loaded for it and dropped after; scores the result on every sample of the group, loading each content list once; adds the proposal. A generator failing on a group, finding nothing, or missing on the instance is a warning in the report; the other proposals stand. A lost lease still stops the analysis |
| `LearningReport` | The evidence gains `generation`: the search samples, candidates, evaluations, `exhausted`, the moves kept with their scores and gains, the schemes dropped with the reason, and the duration |
| `LearningSessionRepository` | `NewProposal.profile` (`ProposedProfile`: name, YAML, tree as JSON, SHA-256 of the YAML, as `gata_extraction_profiles` stores them) is written to `source`, `definition` and `sha256`; `ProposalRow` reads `source` |
| `LearningSessionService` | The report's proposal view gains `source` |
| `LearningProperties`, `application.yaml` | `induction.max-documents` (8) |

- The columns for a generated profile are in `V1_13` already; no migration.
- Time: the search scores each draft on up to 8 documents, about half a second each, so 300 evaluations is at most some 20 minutes per group; the log line of each proposal gives the time, the evaluations and the documents.

Tests: `GreedyProfileSearchTest` (with a stand-in score: the moves kept and their order, the minimum gain, each draft scored once, the evaluation limit, the heartbeat, the same result twice); `InductionGeneratorTest` (a chapter-dash manual to a written profile with its evidence, the baseline's chunking kept, nothing proposed without numbering or without a gain, the heartbeat); `GeneratedProposalTest` (each flag, holdout against training comparison, means); `LearningAnalyzerGenerationTest` (Mockito: the proposal beside EXISTING with its YAML, hash and evidence, the generator given TRAIN samples only and at most `max-documents`, each list loaded once, a failure, nothing to propose, a lost lease, a missing generator, two generators of one kind refused); `LearningSessionServiceTest` (a generated proposal read back with its YAML and generation evidence). The search, generator and proposal tests ran here with the 6a and 6b tests (42); the analysis step ran here against stand-ins for the same cases. Benchmark: on the main-volume group the induced profile's holdout score is at least `mil-std`'s minus 0.02, with page-label agreement at least as high; the time per group is recorded.

### Stage 7: chat-model generator

Package `net.peaxy.gata.intake.learning.llm`. Delivered in two parts, then the benchmark once its data is in the project.

**7a: the prompt and what is built from the answer (pure).**

| File | Content |
|---|---|
| `learning/profile-format.md` (classpath) | The profile reference the model reads: every structure field, the heading kinds, the named groups each needs (`number`, `parts`, `title`, `rest`, `key`), depth against depth offset, run-in, heading templates, number maps, body titles, unnumbered titles, prefix sequence, page labels, DOTALL, rule order; `mil-std`'s and `generic`'s rules as examples. Part of the prompt version |
| `ProfileAnswer` | The answer's records, in schema order: `description`, then `headings` (each `name`, `why`, `kind`, `in`, `pattern`, `depth`, `depthOffset`, `runIn`, `heading`, `numberMap` as from/to pairs), `bodyTitles` (each `why`, `pattern`), `unnumberedTitles`, `prefixSequence`, `pageLabels` (nullable). A reason comes before the field it explains, so the model has written why before it writes what |
| `ProfileAnswerTree` | The answer as a profile tree in `ProfileParser`'s shape: name, description, structure, the baseline's chunking; empty and null fields left out. Also the reasons, per rule and per body title, for the comments |
| `ProfileYamlWriter` (6b, extended) | `writeTree(tree, header, ruleComments, bodyTitleComments)`: any profile tree with comments; `write(draft, header)` uses it |
| `HeadingSamples` | The training candidates grouped by shape (`CHAPTER N`, `N-N.N`, `(l)`, an unnumbered title), counted per shape with examples; and up to `heading-samples` candidates taken in turn from each shape in document order, each with its block kind, document, page and whether a given structure made it a heading |
| `StructureFeedback` | What a built document shows about a profile: sections and numbered sections, out-of-sequence numbers, empty headings (examples), the largest section and its share, and which candidates were found as headings (heading texts and candidates compared on letters and digits only, so run-in punctuation does not matter) |
| `ProfileGenerationPrompt` | The system prompt (task, rules, the format reference), the first message (baseline name and YAML, its feedback per document, shape counts, samples), the repair message (previous answer, parser problems), the round message (previous answer, its training score against the baseline's, headings still missed, empty headings), the response schema, and `version()` from all of them |

Tests: `ProfileAnswerTreeTest` (a full answer to the tree `ProfileParser` reads, nulls and empties left out, reasons kept per rule, the tree written and read back as YAML); `HeadingSamplesTest` (shapes counted, sampling in turn across shapes, the limit, found flags); `StructureFeedbackTest` (empty headings, the largest section, run-in headings found despite punctuation); `ProfileGenerationPromptTest` (each message holds what it should, the schema's order and enums, the version a stable fingerprint); `ProfileYamlWriterTest` additions (a tree with comments).

Built as planned. The writer double-quotes a string with a line break or another control character, since a single-quoted YAML string reads a line break back as a space. A sample keeps an equal share of the limit per shape, a small shape passing on what it cannot use, spaced evenly through each shape. A heading of fewer than three letters and digits must match the whole line to count as found. 19 of the new tests ran here against stand-ins, and the 36 induction tests again after the writer change; the written YAML of the full answer, a minimal one, a description with a line break, and the three 6b drafts each read back equal to its tree. The tests that need `ProfileParser`, `YAMLMapper` and the structure builder run only in the build.

**7b: the generator and the analysis.**

- `LlmProfileGenerator` behind `ProfileGenerator`: scores the baseline on the training documents for its feedback, then the repair and round loop of section 5, keeping the best valid round; empty when no round gives a valid profile. Holds one chat permit per call, so its calls queue with the pipeline's.
- `ProfileScoring.evaluate(tree, lists)`: each document's `ProfileEvaluation`, for the feedback.
- `GenerationRequest` gains the baseline's YAML.
- Proposals record `model`, `prompt_version`, `prompt_tokens` and `output_tokens` (the columns are in `V1_13`); `NewProposal` and `ProposalRow` carry them, and the report's proposal view shows them.
- `LearningReport.Generation` gains the model's rounds: each round's score, repairs and parser problems, and the tokens.
- `LearningAnalyzer`: the chat server unavailable stops that generator for the rest of the analysis with one warning; other failures stay per group.
- `gata.learning.llm.max-tokens`: the output limit of one call.

Tests: `LlmProfileGeneratorTest` with a stubbed `LlmService`: parser problems returned for repair, the repair limit, the best round kept, a cut-off asked again, nothing valid failing the group; `LearningAnalyzerGenerationTest` additions (the chat server unavailable stops the LLM generator and leaves the DETERMINISTIC proposals). Benchmark: both methods on every group, with the comparison table written to `claude/learning-benchmark/results.md`.

Built as planned, with these specifics:

- `LlmProfileGenerator` (version `llm-1`): the profile is named `llm-<first 8 of the session id>-g<group>`, beside the induced one of the same group. A round with no valid answer after its repairs is recorded with its problems, and the next round starts from the first message again while no round has been valid; otherwise each round gets the previous valid round's profile. The best round is kept even when it does not beat the baseline; the analysis flags it. No valid profile in any round fails the group with the last problems, as a warning in the report. The YAML's header names the model, the session and group, the generator and prompt versions, and the chosen round's score against the baseline's.
- An answer refused for any reason (cut off, unreadable as the schema, a 4xx) is asked once more with another seed and a temperature of at least 0.7, inside the same permit; a cut-off answer's output tokens are counted.
- `ModelUse (model, promptVersion, promptTokens, outputTokens)` on `GeneratedProfile`, `NewProposal`, `ProposalRow` and the report's proposal view; written to the `V1_13` columns. Each record keeps a constructor without it, so code that makes proposals without a model is unchanged.
- `LearningReport.Round (round, score, repairs, problems)` in `Generation.rounds`; the rounds with a score are also its `steps`, each with its gain over the baseline.
- `gata.learning.llm.max-tokens` defaults to 8192 and can be set with `LLM_LEARNING_MAX_TOKENS`.
- `LearningTestProperties` is public, for the generator packages' tests.

The loop ran here against a scripted chat model for every case of `LlmProfileGeneratorTest`; the analysis's step for an unavailable server in a `BOTH` analysis ran against stand-ins; the 62 plain tests of stages 6 and 7a pass again. The Mockito tests run in the build.

### Stage 8: review, accept, apply

Delivered in two parts.

**8a: review, preview, accept, reject.** Proposal endpoints sit under their session, so the session's access rule covers them and no resource type is added; the service checks that the proposal belongs to the session.

| Endpoint | Access | What it does |
|---|---|---|
| `GET /learning-sessions/{sessionId}/proposals/{proposalId}` | `LEARNING_SESSION` READ | The proposal: scores, flags, evidence, model, and the YAML of a generated one |
| `GET …/proposals/{proposalId}/preview?documentId=…` | `LEARNING_SESSION` READ | The outline, score, agreement and diagnostics the proposal's profile gives one sample of the session (a document that is not a sample is refused) |
| `POST …/proposals/{proposalId}/accept` `{"name": …, "yaml": …}` | `LEARNING_SESSION` WRITE, customer key | Saves the profile as the customer's (the same YAML again gives the existing version) and marks the proposal `ACCEPTED` with that profile |
| `POST …/proposals/{proposalId}/reject` | `LEARNING_SESSION` WRITE | Marks it `REJECTED`; a profile already saved stays the customer's |
| `POST /documents/{documentId}/extraction-preview` (YAML body) | `DOCUMENT` READ | The preview of an unsaved profile, for trying an edit before accepting it |

- **Accept.** Both fields are optional. `yaml` is an edited profile, saved instead of the proposal's. `name` renames it: the top-level `name:` line of the YAML is replaced, so the comments stay. An `EXISTING` proposal is accepted as it is (its profile is already stored) and refuses both fields, since an edit is a new customer profile. Saving is `ExtractionProfileService.create`, so an invalid YAML is a 400 listing every problem. Accepting needs a customer key, because it adds to the customer's profiles, as saving a profile does; a project key can still apply existing profiles by id.
- **An edit is not scored in the request**, because scoring means building every sample of the group (minutes). The preview shows it on any one sample, and once accepted it is a stored profile, so the next analysis ranks it with the other existing profiles.
- **States.** Any proposal that is not `SUPERSEDED` may be accepted, rejected, or accepted again with another edit, while the session is open and not analyzing (`NotReady` while analyzing, `Conflict` when closed). A `SUPERSEDED` proposal is refused. Accepted and rejected proposals keep their status through later analyses, because a new analysis supersedes only `PROPOSED` ones, so a decision made before analyzing again still counts. The accept and reject updates name the open statuses in their `WHERE`, so a proposal superseded meanwhile is never changed. More than one proposal of a group may be accepted: the project then has both as candidates, and each document gets the better scoring one.
- `ProfileRecommendationService.previewDraft(documentId, yaml)`: the preview for a profile that is not stored, with the same outline and diagnostics as the stored preview.

Tests: `LearningProposalServiceTest` (accept a generated proposal, renamed, edited; the existing version returned for the same YAML; accept an `EXISTING` one without saving and refuse an edit of it; superseded, closed, analyzing and unknown refused; reject after accept; the preview refused for a document outside the session and using the proposal's YAML); `ProfileRenameTest` (the name line replaced, quoting, a YAML without one refused). The accept and reject SQL against Postgres.

Delivered as planned: `LearningProposalService` holds the rules, and `LearningSessionController` the four endpoints. `ProfileRecommendationService` and `ExtractionProfileController` gain the draft preview; the preview's document loading is shared by both previews. `LearningSessionService.view(ProposalRow)` is package-visible so both services return proposals the same way. `ProfileRenameTest` (3) ran here; the service's rules ran against stand-ins for the cases of `LearningProposalServiceTest` (12); against Postgres 16 the lookup is limited to the session, accept, accept again, reject and accept after reject change one row, a superseded proposal none, a later analysis leaves an accepted proposal accepted, and the check refuses `ACCEPTED` without a profile.

**8b: apply with accepted proposals, re-run suggestions, refresh.**

Built this way:

- **Apply.** `POST /learning-sessions/{sessionId}/apply` with no body, or without `candidateProfileIds`, uses the profiles of the session's accepted proposals, by group and generator, each once; with none accepted it is refused (400). With `candidateProfileIds` it uses those, as before. The response adds `rerun`: how many completed documents of the project certainly get another profile on their next run (their run recorded a profile that is not among the new candidates, and the document has no profile of its own), and the path of the suggestions. Counting is one query; scoring each document would make apply take minutes on a large project.
- **Suggestions.** `GET /projects/{projectId}/extraction-profiles/rerun-suggestions?offset=0&limit=50` (`PROJECT` READ; limit at most 200): for each completed document in file name order, the profile its next run would get (resolved as the steps would, without the run's recorded profile), and when that differs from the recorded one, both profiles, both scores on the document, which rule chose the new one, and the step to refresh from. A page reports how many documents it checked and whether more follow. Nothing runs on its own.
- **Which step to refresh from.** Steps 310, 320 and 400 each build the structure from the run's recorded profile, and the first of them to run records it, so tables and chunks always come from one structure. A refresh therefore clears the recorded profile only when it starts at or before the first of those steps in the run's step list (310 for PDFs, 400 for files without table steps): then every step that builds the structure runs again and the first resolves the profile anew. A refresh from a later step keeps it. The suggestion names that step; with mode `FAILED`, steps 310 and 320 keep their stored page reads and table descriptions where the tables are unchanged, so the refresh costs mainly the chunks and what is built on them.
- The rule is in `RunRefreshRepository.request`'s statement (the run's new step list and the structure steps are both in it), so the refresh endpoints and their callers are unchanged.

Tests: `RerunSuggestionServiceTest` (no change, a change with both scores and the step, a run without a recorded profile, output gone, paging, bounds); `LearningSessionServiceTest` additions (apply with the accepted profiles, a given list winning, none accepted refused, the count in the response, a cancel without one). The refresh statement against Postgres: from 300 and 310 on a PDF run, from 320 and 400, from 400 on a run without table steps, from 700, and a running run.

Delivered as planned, in `RunRefreshRepository` (`STRUCTURE_STEPS`, `profileStep`, the statement), `ExtractionProfileRepository.completedDocuments` (active documents only), `RerunSuggestionService` and its own `RerunSuggestionController`, and `LearningSessionRepository.acceptedProfiles` and `documentsOutsideCandidates`. `CloseResult` gains `rerun`, null after a cancel, and keeps its two-field constructor. The statement, the count, the page and the accepted profiles ran against Postgres 16 with the expected results; `apply` and the suggestions ran against stand-ins for the cases of their tests; the Mockito tests run in the build.

- The session's `report` stays as it was at apply, so the record shows what was decided and from what.

### Stage 9: drift in ACTIVE mode

- **`V1_14__extraction_fit.sql`:** `gata_ingestion_runs.extraction_score` and `extraction_agreement`, both between 0 and 1 or NULL, with comments. Idempotent.
- **Step `chunk`** measures the structure it chunked (the one built with the run's profile and the project's split-word decisions): `ProfileScore` and `OutlineAgreement.overall()`, recorded with `RunRepository.setExtractionFit` and shown in the step's details. Recording is best effort: a lost lease is caught by the step's own check after it. An uploaded image has no structure and records nothing. Every chunk attempt records again, so a refresh that changes the profile changes the score.
- **`GET /projects/{projectId}/extraction-fit?since=…`** (`PROJECT` READ), from the active runs of the project's active documents:
  - per profile: documents scored, mean score, mean agreement, and how many fit weakly (score below `fit.weak-score`);
  - the recent window: the last `fit.window` scored documents by completion, how many fit weakly, their share, and the weak ones (file name, run, profile, score, agreement, completed);
  - `learningSuggested`: true when the window holds at least `fit.min-documents` documents and the weak share is above `fit.suggest-share`, with the reason in words. A project with an open session is not suggested one, and the report names the session;
  - documents not scored (completed before this stage, or images), counted.
  The report only suggests; a person starts the session.
- **Settings** `gata.learning.fit`: `weak-score` 0.5 (the score below which no profile fits well, as recommendations use it), `window` 50, `suggest-share` 0.2, `min-documents` 10.

Tests: `ChunkingFitTest` (the step's measure equals `ProfileScore` and `OutlineAgreement` on the structure, the penalty for numbers out of sequence, rounding); `ExtractionFitTest` (per-profile means, the window and its weak share, the limit itself not suggesting, the minimum, an open session, unscored documents, an empty project); the report's query and the migration against Postgres.

Delivered as planned. The report is `ExtractionFit` (pure, built from the rows), read by `ExtractionFitRepository` and served by `ExtractionFitController`; `RunRepository.setExtractionFit` is guarded by the lease like the other run updates, and step 400 records the fit before its lease check and puts it in the step's details and log line. `ExtractionFitTest` (7) ran here; `V1_14` ran twice against Postgres 16, its check refused a score of 1.2 and an agreement of -0.1, and the report's query returned the active documents with completed runs, newest first, with `since` applied. `ChunkingFitTest` and the changed `RunRepository` and `ChunkingStepHandler` compile only in the build, against the pipeline.

### Stage 10: docs

Written to the project as docs, not delivered in a zip: no code changes.

| Doc | Content |
|---|---|
| `claude/extraction-learning.md` (new) | The how-to of section 9, with curl in the runbook's style (bash, `$GATA`, `$H`, `$J`, `jq`) and the Peterbilt Trucks project of the runbook as the worked example; the report and proposal fields, flags, exclusions, the fit report, the settings, troubleshooting |
| `claude/enums.md` (new) | `CodedValue` and `@Catalogued`; adding a coded value (the enum, its columns, the `CHECK` in a new migration); the rules `EnumCatalog` applies; both verifiers and their messages; `GET /api/v1/enums` for UI developers; the `Step` enum and its two forms; what stays a number |
| `claude/mineru-content-list-extraction.md` | Section 4 becomes "Choosing profiles for a project": a learning session, pointing to the how-to, and the manual hold as the alternative; steps named by code and id throughout |
| `authored-documents.md`, `table-classification.md`, `mineru4-upgrade.md`, `chunk-images.md`, `source-model.md` | Steps named by code and current id; migrations named by the baseline file that holds the objects (`V1_03` to `V1_10`), since the numbered migrations they cite are folded into it |
| `claude/dev-runbook.md` | Reset: the baseline and the idempotent migrations after it, the version reached, the verifier lines at startup. Status: learning sessions and the fit report. Evaluation: the profile benchmark. Known errors: a verifier failure at startup |
| `claude/tenancy-readiness.md` | `gata_learning_sessions` is a tenant table (`project_id`), samples and proposals are its children; the analysis job is a claim point in R6 |
| `claude/key-management-plan.md` | `LEARNING_SESSION` in `ResourceType` and the resolver table; the learning, proposal, fit, rerun-suggestion, draft-preview and enum endpoints in the endpoint table; the schema section names `V1_03` |

The benchmark results (`claude/learning-benchmark/results.md`) wait for the benchmark data.

Delivered as planned. `claude/extraction-learning.md` and `claude/enums.md` are new. `mineru-content-list-extraction.md` section 4 is now "Choosing profiles for a project", and its section 6 keeps only the open limits. The five older docs name steps by code and id, and they point to the baseline file that holds the objects they describe (`V1_03`, `V1_05`, `V1_10`, `R__views.sql`). The runbook gains the migration rules and verifier lines in its reset section, the hold at `parse_authored`, learning sessions and fit in its status section, the benchmark in its evaluation section, and verifier failures among its known errors. `tenancy-readiness.md` adds the learning tables and their claim. `key-management-plan.md` adds `LEARNING_SESSION`, the 17 session, proposal, fit, suggestion and draft-preview endpoints, and the enum endpoints.

**Correction found while writing the how-to.** A run waits when its next step comes after its hold point. Holding at `parse_mineru` (200) therefore stopped an authored file (md, txt, csv, xlsx) at `upload`, before its own parsing step `parse_authored` (210), and it never became a parsed sample. Sessions now hold at `parse_authored` (210), the last parsing step: a PDF stops after `parse_mineru`, an authored file after `parse_authored`, an image after `upload` as before. `ExtractionProfileRepository.parsedDocuments` and `parsedDocument`, which recommendations and both previews read, accept a run that finished either parsing step, so an authored sample can be previewed. Delivered as `stage10-hold-fix.zip`: `LearningSessionService` (`HOLD`), `ExtractionProfileRepository` (`PARSE_STEPS`), `LearningSessionServiceTest`. Both lookups ran against Postgres 16 with a PDF parsed by MinerU, a Markdown file parsed by GATA, and an image: the first two found, newest first.

## 9. How-to outline

`claude/extraction-learning.md`, written from the built code:

1. When to learn: a new project, a new document family, or the fit report of stage 9.
2. Start a session, upload 10 to 20 documents that represent the project (all families, in proportion), and watch them parse.
3. Analyze, choosing the method; what the report columns mean, the flags, and why a document was excluded.
4. Review a proposal: preview its outline on two or three samples, especially holdout ones; read the evidence comments; edit the YAML when needed.
5. Accept, apply, and check the first released runs; decide which suggested completed documents to re-run from step `chunk`.
6. Learning again later, and adding already parsed documents as samples.
7. A worked example with Peterbilt Trucks service manuals.
8. Troubleshooting: no proposal better than an existing profile, a group of one, a model error, a session left open.

## 10. Done when

- No `Steps` class and no step number literal in Java outside `Step`; `?fromStep=chunk` and `?fromStep=400` refresh the same way; a database whose step catalog differs from the enum stops startup with a message naming the step.
- `GET /api/v1/enums` lists every catalogued enum with labels and descriptions; removing a value from a `CHECK` without removing it from its enum stops startup.
- A project with no hold: start a session, upload 12 SG818 volumes; all parse and wait; analyze with `BOTH`; the foldouts are excluded, main volumes and appendices are separate groups, each with an existing and two generated proposals and the comparison in the report.
- Accepting the main-volume proposal and applying releases every sample run at step `describe_images` without parsing again, and their step `chunk` records the accepted profile.
- Cancelling with `release=false` leaves the runs held and the project `ACTIVE`.
- A second instance does not run an analysis already claimed; killing the instance mid-analysis resumes it elsewhere.
- The benchmark table in `claude/learning-benchmark/results.md` compares both methods with the reference outlines.

## 11. Decisions

- **Mode.** `LEARNING` is derived from an open session, not a project column.
- **Methods.** `DETERMINISTIC` is the default; `LLM` and `BOTH` are chosen per analysis.
- **Proposals.** A proposal stays in the session until accepted, so customers' profile lists do not fill with drafts.
- **Completed documents.** Applying suggests which completed documents would get a different profile; the person decides which to re-run from step `chunk`.
- **Drift.** The fit report suggests a learning session; it never starts one.
- **Steps.** `Step` is the single source in Java; the number stays in storage, step lists and payloads, with the code beside it in responses.
- **Coded values.** Stored codes do not change. Labels and descriptions are English and live in the enum constants. Every coded column has a `CHECK` and an enum, enforced at startup.
- **Migrations.** `V1_01` to `V1_10` are frozen. Every schema change is a new migration (`V1_11` onward), written to be idempotent, so existing databases upgrade without a reset.
