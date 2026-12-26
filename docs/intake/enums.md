# Coded values and the enum catalog

Every value GATA stores or returns from a fixed set (a status, a kind, a reason, a pipeline step) is a constant of a Java enum with a stable code, a label and a description. The enums are collected in one catalog, served to the UI by `GET /api/v1/enums`, and checked against the database at startup, so a value cannot exist in the schema without its enum or in the enum without the schema.

## 1. The two types

Both live in `gata-core` (`net.peaxy.gata.core.catalog`), so enums of the release format, which GATA-CHAT also reads, are catalogued where they are declared.

```java
/** A value GATA stores or returns from a fixed set, with what a person reads for it. */
public interface CodedValue {
    String code();          // as stored and sent: the constant name unless the column says otherwise
    String label();         // short, for a UI ("Retry scheduled")
    String description();   // one sentence
    default Map<String, Object> attributes() { return Map.of(); }   // Step: id, phase, service
}

/** Puts an enum in the catalog under a name and ties it to the columns that store it. */
@Target(ElementType.TYPE) @Retention(RetentionPolicy.RUNTIME)
public @interface Catalogued {
    String name();                       // "sampleExclusion": lower camel case, unique
    String description();
    String[] columns() default {};       // "gata_learning_samples.excluded_reason"
}
```

A catalogued enum:

```java
/** Why a sample is left out: gata_learning_samples.excluded_reason. */
@Catalogued(name = "sampleExclusion", description = "Why a learning sample is left out.",
        columns = "gata_learning_samples.excluded_reason")
public enum SampleExclusion implements CodedValue {

    NO_STRUCTURE("No structure",
            "No profile finds headings to learn from, as in a foldout drawing volume."),
    PARSE_FAILED("Parsing failed",
            "The sample's parsing step failed, so there is no content to learn from."),
    IMAGE("Image",
            "An uploaded image has no parsing step and no headings."),
    EXCLUDED_BY_USER("Excluded",
            "Left out by a person.");

    private final String label;
    private final String description;

    SampleExclusion(String label, String description) {
        this.label = label;
        this.description = description;
    }

    @Override public String code() { return name(); }
    @Override public String label() { return label; }
    @Override public String description() { return description; }
}
```

- **Codes are the stored values unchanged.** Most are the constant name; a few are not, because the column already held another form: `IndexPrecision` stores `halfvec` and `vector` (its SQL type names), and `TableIssueType` stores `ColumnMismatch` beside the constant `COLUMN_MISMATCH`. Jackson writes the code.
- **Labels and descriptions are English and written in the constants**, so a value and its text are declared together and the compiler makes every constant have them.
- **Declaration order is the order a UI shows**, served as `order`.
- **One set of values, one enum.** Two enums with the same values become one (`common.ProfileScope` for extraction and question profiles; `gata-core`'s `release.ChunkKind` for chunks). A column that holds a subset of another column's values gets its own enum, because that subset is what the column means: `AttemptStatus` (the step log, without `PENDING`) beside `StepStatus` (the run), and `SplitWordDecision` (a project's decision, without `UNDECIDED`) beside `SplitWord.Decision` (a run's).
- **API-only values** (derived states, request parameters) are catalogued without columns, so the UI can label them too.

## 2. Adding or changing a coded value

### A new value in an existing enum

1. Add the constant with its label and description.
2. If the enum names columns, write a new migration that replaces each column's `CHECK` with the new list. Migrations up to `V1_10` are the frozen baseline; every change is a new file after the last one, written so it can run twice:

   ```sql
   ALTER TABLE gata_learning_samples DROP CONSTRAINT IF EXISTS gata_learning_samples_excluded_reason_ck;
   ALTER TABLE gata_learning_samples ADD CONSTRAINT gata_learning_samples_excluded_reason_ck
       CHECK (excluded_reason IN ('NO_STRUCTURE', 'PARSE_FAILED', 'IMAGE', 'EXCLUDED_BY_USER', 'TOO_LARGE'));
   COMMENT ON COLUMN gata_learning_samples.excluded_reason IS '...the new list, with what each value means...';
   ```

3. Handle the constant wherever the enum is switched on. Switches over coded enums are exhaustive, so the build lists each place.

The enum and the `CHECK` change in the same commit. A build with the enum changed and the old schema, or the reverse, stops at startup (section 4) rather than failing on the first row that uses the value.

### A new coded column

1. A `CHECK (column IN (...))` in the migration that adds the column, and a `COMMENT` on it.
2. An enum implementing `CodedValue`, annotated `@Catalogued` with a new name and the column as `table.column`. An existing enum claims the new column instead when the values are the same set.
3. Repositories write `code()` and read with a lookup on the code, never with literals.

A list of strings on a column that no enum claims stops startup, so a coded column cannot be added without its enum.

### What stays a number

- **Thresholds, weights and limits** (`ProfileScore`'s weights, margins, the maximum of 10 candidate profiles, the 1 to 20 question range) are quantities. They are named constants or configuration, used by the `CHECK` and the Java check from one constant where both exist.
- **Rotation** (0, 90, 180, 270) is degrees from a fixed set: a quantity, with a `CHECK` of integers, which the verifier does not read.
- **Page indexes, ordinals and counts** are data.
- **Document types** are rows of `gata_doctypes`, served from the catalog's `lookups`.

## 3. Pipeline steps

`Step` (`net.peaxy.gata.intake.ingestion.step`) is the single source for steps in Java, catalogued as `step`:

| Id | Code | Phase | Service |
|---|---|---|---|
| 100 | `upload` | INTAKE | |
| 200 | `parse_mineru` | PARSING | MINERU |
| 205 | `reread_text` | PARSING | |
| 210 | `parse_authored` | PARSING | |
| 215 | `check_language` | PARSING | |
| 300 | `describe_images` | ENRICHMENT | VISION |
| 310 | `reread_table_pages` | ENRICHMENT | VISION |
| 320 | `extract_tables` | ENRICHMENT | CHAT |
| 400 | `chunk` | CHUNKING | |
| 500 | `context_lines` | POST_CHUNKING | CHAT |
| 600 | `questions` | POST_CHUNKING | CHAT |
| 650 | `document_facets` | POST_CHUNKING | CHAT |
| 700 | `embed` | INDEXING | EMBEDDING |
| 1000 | `completed` | DONE | |

- **The number stays where steps are stored and ordered:** `current_step`, `hold_after_step`, step lists and arrays, the seed, and JSON payloads, which carry both forms (`"currentStep": 400, "currentStepCode": "chunk"`). Ordering, the gaps between ids, and the array checks depend on it.
- **Input takes either form.** Request parameters, bodies and configuration accept `400` or `chunk` (`?fromStep=chunk`, `"holdAfterStep": "parse_mineru"`, `gata.worker.lanes.llm.steps: [describe_images, ...]`), through `StepConverters` and the enum's JSON creator.
- **Logs, errors and step details** write `400 (chunk)`.
- **Docs** name a step by its code and id: step `chunk` (400).

## 4. Startup checks

Two `ApplicationRunner`s run after Flyway and before the worker starts. Either one failing stops startup with one message listing every difference.

**`StepCatalogVerifier`** compares `gata_ingestion_steps` and `gata_first_step()`/`gata_last_step()` with `Step`:

```
The step catalog (gata_ingestion_steps) does not match the Step enum:
  - step 310 is 'table_pages' in the catalog and 'reread_table_pages' in the enum
The database was seeded by another build. Reset it (GATA_DEV_RESET=true) or align V1_10__seed_data.sql and Step.
```

On success it logs `Step catalog matches the Step enum: 14 steps, 100 (upload) to 1000 (completed)`.

**`EnumCatalog`** scans `net.peaxy.gata` for `@Catalogued` types, nested enums included, and refuses: a type that is not an enum or does not implement `CodedValue`; a name that is not lower camel case or is used twice; a column that is not `table.column` in lower case or is claimed twice; an enum without constants; a constant without a code, label or description; two constants with one code.

**`CodedValueVerifier`** reads every `CHECK` constraint of the schema with `pg_get_constraintdef` and compares it with the catalog:

- `CheckConstraintParser` takes each `column = ANY (ARRAY[...])` (how Postgres rewrites `IN`) and each `column = 'literal'` as a list of the column's values. A column's set is the union of its lists across the table's constraints, because a constraint may repeat a subset in a condition (the step log's outcome check does). An equality inside a condition gives a subset, which the union absorbs; `<>`, `<=`, `>=` and `NOT IN` give nothing; lists on function results (`num_nulls(a, b) IN (0, 4)`) are ignored.
- It fails when a claimed column's set differs from its enum's codes, when a claimed column has no list, and when a list of strings is on a column no enum claims. Lists of numbers on unclaimed columns pass: those are quantities.

```
CHECK constraints and catalogued enums disagree:
  - gata_learning_samples.excluded_reason: enum sampleExclusion has TOO_LARGE, which the CHECK does not allow
Change the enum and the CHECK together (claude/enums.md), or reset a dev database migrated by another build (GATA_DEV_RESET=true).
```

On success it logs `Coded values match their CHECK constraints: N enums, M columns`.

Not checked: arrays of codes (`gata_learning_proposals.flags`, checked with `<@` against an array literal, which the parser does not read) and values inside JSON (`gata_tables.issues[].type`). Their enums are catalogued and their tests compare them with the schema or the sealed type they mirror.

## 5. The API

```
GET /api/v1/enums              every catalogued enum, and the lookups
GET /api/v1/enums/{name}       one enum by catalog name; 404 problem detail for an unknown name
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
        { "code": "PENDING", "label": "Waiting", "description": "Waiting to be claimed, possibly for a retry.", "order": 1, "attributes": {} },
        { "code": "FAILED", "label": "Failed", "description": "Stopped; needs a retrigger.", "order": 4, "attributes": {} }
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

For UI developers:

- **Any key may read it** (`@Unscoped(READ)`): the values describe the API, not a tenant's data.
- **Load it once.** The body is built at startup and served with an `ETag` (a hash of the body) and `Cache-Control: max-age=3600`; `If-None-Match` gets 304. The ETag changes whenever a label does, even within one build version.
- **Translate by catalog name and code**: a run's `stepStatus` `FAILED` shows as the `label` of that value, with its `description` as a tooltip. Unknown codes should not occur; if one does, show the code.
- **Sort and filter by `order`**, the declaration order.
- **Steps** come with `attributes.id`, so a UI can match `currentStep` (a number) as well as `currentStepCode`.

```bash
curl -s -H "$H" $GATA/api/v1/enums | jq -r '.enums[] | "\(.name)\t\(.columns | join(","))\t\([.values[].code] | join(" "))"'
curl -s -H "$H" $GATA/api/v1/enums/proposalFlag | jq '.values[] | {code, label, description}'
```

## 6. The catalog

| Catalog name | Stored in | Values |
|---|---|---|
| `step` | step ids everywhere | 100 … 1000 (section 3) |
| `phase` | (derived) | INTAKE, PARSING, ENRICHMENT, CHUNKING, POST_CHUNKING, INDEXING, DONE |
| `modelService` | `gata_service_status.service` | MINERU, CHAT, VISION, EMBEDDING |
| `stepStatus` | `gata_ingestion_runs.step_status` | PENDING, RUNNING, DONE, FAILED |
| `attemptStatus` | `gata_ingestion_step_log.status` | RUNNING, DONE, FAILED |
| `attemptOutcome` | `gata_ingestion_step_log.outcome` | DONE, SKIPPED, RETRY, GAVE_UP, FAIL, LEASE_LOST, INTERRUPTED, PAUSED |
| `stepResultStatus` | `gata_run_step_results.status` | DONE, PARTIAL, SKIPPED, FAILED |
| `refreshMode` | `gata_ingestion_runs.refresh_mode` | STALE, ALL, FAILED |
| `documentStatus`, `retireReason` | `gata_documents.status`, `.retired_reason` | ACTIVE, RETIRED; MISSING, MANUAL, PARENT |
| `sourceType` | `gata_sources.type` | UPLOAD, OBJECT_STORE, CONFLUENCE, GDRIVE, JIRA |
| `syncTrigger`, `syncStatus` | `gata_source_syncs.trigger`, `.status` | SCHEDULE, API; RUNNING, DONE, BLOCKED, FAILED |
| `imageStatus`, `imageSkipReason`, `imageKind` | `gata_images.status`, `.skip_reason`, `.kind` | DESCRIBED, SKIPPED, FAILED; TOO_SMALL, …; DIAGRAM … OTHER |
| `tablePageReason`, `tableReadMethod`, `tablePageStatus` | `gata_table_extractions.reason`, `.method`, `.status` | MISSING_ROWS, IMAGE_TABLE, UNRELIABLE; VISION, TEXT_LAYER; READ, FAILED |
| `tableCategory`, `descriptionStatus`, `tableSkipReason`, `tableKind` | `gata_tables.category`, `.description_status`, `.skip_reason`, `.kind` | REAL_COMPLETE …; PENDING, DESCRIBED, SKIPPED, FAILED; NOT_A_DATA_TABLE …; PARTS_LIST … OTHER |
| `tableIssueType` | `gata_tables.issues[].type` (JSON) | ColumnMismatch, CollapsedHeader, … |
| `chunkKind` | `gata_chunks.kind` | TEXT, TABLE_DESCRIPTION, TABLE_ROWS, DRAWING, FIGURE |
| `sectionKind` | `gata_sections.kind` | ROOT, CHAPTER, APPENDIX, SECTION, NUMBERED, TITLED, NAVIGATION |
| `referenceKind` | `gata_chunk_references.kind` | SECTION, TABLE, FIGURE, DOCUMENT |
| `splitDecision`, `splitRule` | `gata_run_split_words.decision`, `.rule` | JOIN, KEEP, UNDECIDED; VOCABULARY … |
| `projectSplitDecision`, `decisionSource` | `gata_split_word_decisions.decision`, `.source` | JOIN, KEEP; MODEL, REVIEWER |
| `spacedClauseOutcome` | `gata_run_spaced_clauses.outcome` | REPAIRED, AMBIGUOUS, UNRESOLVED, DECIDED |
| `spacingDecisionSource` | `gata_spacing_decisions.source` | MODEL, REVIEWER |
| `termSource` | `gata_run_terms.source` | TEXT, TABLE |
| `generationStatus` | `gata_chunk_contexts.status`, `gata_chunk_question_sets.status`, `gata_document_facet_sets.status` | DONE, FAILED |
| `facetKind`, `facetStatus`, `facetSource` | `gata_document_facets.facet`, `.status`, `.source` | MAKE, MODEL, COMPONENT, YEAR, DOC_TYPE; PROPOSED, CONFIRMED, REJECTED; MODEL, REVIEWER |
| `vectorVariant` | `gata_chunk_embeddings.variant` | CONTENT, QUESTION |
| `failureItemType`, `failureKind` | `gata_llm_failures.item_type`, `.kind` | CHUNK, IMAGE, TABLE, TABLE_PAGE, DOCUMENT; TRUNCATED, INVALID_JSON, NO_USABLE_ANSWER, REJECTED, TIMED_OUT |
| `spaceStatus`, `pooling`, `distance`, `indexPrecision` | `gata_embedding_spaces` | BUILDING, ACTIVE, RETIRED; LAST_TOKEN, MEAN, CLS; COSINE; halfvec, vector |
| `canaryRole`, `checkContext` | `gata_embedding_canaries.role`, `gata_embedding_checks.context` | DOCUMENT, QUERY; REGISTER, STARTUP, EMBED_STEP, BACKFILL, MANUAL |
| `releaseChannel`, `releaseStatus`, `releaseExclusionReason` | `gata_releases.channel`, `.status`, `gata_release_documents.exclusion_reason` | QA, VALIDATION, PRODUCTION; BUILDING … FAILED; NO_ACTIVE_RUN, NOT_EMBEDDED, QUESTIONS_MISSING |
| `feedbackArrival` | `gata_feedback_imports.arrived_via` | SIDELOAD, SYNC |
| `exportScope`, `exportStatus` | `gata_export_jobs.scope`, `.status` | CUSTOMER, PROJECT; PENDING, RUNNING, DONE, FAILED |
| `keyScope`, `accessLevel`, `revokeReason`, `keyEvent` | `gata_api_keys.scope`, `.access_level`, `.revoke_reason`, `gata_api_key_events.event` | CUSTOMER, PROJECT; READ, WRITE; COMPROMISED, ROTATED, NOT_NEEDED, OWNER_DELETED; CREATED … PLATFORM_USED |
| `learningSessionKind`, `learningStatus`, `proposalMethod` | `gata_learning_sessions.kind`, `.status`, `.method` | EXTRACTION_PROFILE; COLLECTING, ANALYZING, PROPOSED, APPLIED, CANCELLED; DETERMINISTIC, LLM, BOTH |
| `sampleRole`, `sampleExclusion` | `gata_learning_samples.role`, `.excluded_reason` | TRAIN, HOLDOUT; NO_STRUCTURE, PARSE_FAILED, IMAGE, EXCLUDED_BY_USER |
| `proposalGenerator`, `proposalStatus` | `gata_learning_proposals.generator`, `.status` | EXISTING, DETERMINISTIC, LLM; PROPOSED, ACCEPTED, REJECTED, SUPERSEDED |
| `proposalFlag` | `gata_learning_proposals.flags` (an array) | UNVALIDATED, SMALL_GROUP, NOT_BETTER, LOWER_AGREEMENT |
| `parseOcrMode`, `parseTier` | `gata_documents.parse_ocr_mode`, `.parse_tier`; `gata_ingestion_runs.parse_ocr_mode`, `.parse_tier` | AUTO, TXT, OCR; FLASH, BASIC, STANDARD, ADVANCED |
| `projectLanguage` | `gata_project_ingestion_settings.language`, `gata_ingestion_runs.language` | en, fr, es, de, it, pt |
| `textLayerVerdict` | API only (text-layer check) | SAME, SPACING, DIFFERENT, EMPTY |
| `searchMode` | API, release manifests, feedback | as in `gata-core` `search.SearchMode` |
| `tenantState` | API only (derived) | ENABLED, DISABLED, CUSTOMER_DISABLED |
| `tenantEvent` | `gata_tenant_events.event` | DISABLED, ENABLED, DELETED |
| `keyState`, `projectMode`, `sampleState` | API only (derived) | ACTIVE, DISABLED, EXPIRED, REVOKED; ACTIVE, LEARNING; WAITING, PARSED, FAILED, EXCLUDED |
| `profileSelection`, `profileSource`, `profileScope`, `questionProfileSource`, `questionSettingsLayer` | API only | ANY_VISIBLE, PINNED, BEST_OF_CANDIDATES; RUN, DOCUMENT, PROJECT, CANDIDATES, AUTO, DEFAULT; BUILTIN, CUSTOMER; PROJECT, DEFAULT; FAMILY, PROJECT, DEFAULT |
| `blockKind`, `unnumberedTitles`, `chunkExclusion`, `admonitionKind` | extraction profile YAML | TITLE, PARAGRAPH; HEADING, BODY; NAVIGATION, REFERENCES, DECORATIVE_IMAGES; DANGER … TIP |
| `tableCandidateSource`, `tablePartStatus`, `textLayer`, `textOrientation` | API only (table classification) | TABLE_BLOCK, IMAGE_BLOCK; EXTRACTED … IMAGE_ONLY; NATIVE, OCR, NONE, UNKNOWN; HORIZONTAL, VERTICAL, UNKNOWN |
| `metricsBucket`, `failureSource`, `slowSort`, `runOutcome` | API only (metrics parameters) | HOUR, DAY, WEEK; ATTEMPT, ITEM; WALL_CLOCK, PROCESSING, PER_PAGE; COMPLETED, FAILED, OPEN |
| `runState` | API only (derived by `gata_run_status`) | RUNNING, QUEUED, RETRY_WAIT, HELD, DISABLED, FAILED, COMPLETED, COMPLETED_WITH_GAPS |
| `uploadAction`, `stepPhase`, `completeness` | API only | as declared |

`GET /api/v1/enums` is the complete list, with every value and its text.

## 7. Tests

| Test | What it proves |
|---|---|
| `StepTest` | Declaration order is id order; phases follow the hundreds digit; lookups by id and code round-trip; JSON writes the id and reads either form; the enum equals the catalog of `V1_10__seed_data.sql` and the later step migrations (V1_19, V1_28, V1_31), and their step lists use known steps only |
| `StepConvertersTest`, `StepCatalogVerifierTest` | Both input forms through MVC and property binding; every kind of catalog difference |
| `EnumCatalogTest` | Each refusal of section 4, and declaration order kept |
| `CheckConstraintParserTest` | `IN` lists, equalities, integer lists, the step log outcome check, lists inside function arguments ignored |
| `CodedValueVerifierTest` | A value missing from the enum or the `CHECK`, an unclaimed list of strings, a claimed column without a list, a list of numbers passing |
| `EnumCatalogControllerTest` | The response shape, 404, `If-None-Match` answered with 304 |
