# Baseline search

Two unenriched indexes of the same documents, built from the output each run already has, so retrieval can be measured level by level on the same questions: a typical simple RAG pipeline, GATA's structure without any model step, and GATA as it runs. They are for evaluation: never released, never shown to GATA-CHAT, and searched only when a request names them.

## 1. Levels

| Level | Name | What is indexed | Where it comes from |
|---|---|---|---|
| L0 | `SIMPLE` | MinerU's text as returned, fixed 400-token windows with 15% overlap, file name as header | Baseline index, this plan |
| L1 | `STRUCTURE` | GATA's processing without the chat and vision models: text-layer replacements, structure, sections, breadcrumbs, language filter, admonition grouping, word and letter-spacing repair, MinerU's table grids | Baseline index, this plan |
| L2 | GATA content | L1 plus figure descriptions (300), table pages read again (310), tables normalized and described (320), the model's split-word and spacing decisions, context lines (500) when on | The live index, `VECTOR w0` |
| L3 | + keywords | Hybrid search over L2 | `HYBRID w0` |
| L4 | + predicted questions | Step 600 | `HYBRID w0.9 q10` |

L0 against L4 is the proposal's headline. L0 to L1 is what structure buys, L1 to L2 what the model steps buy, L2 to L4 what search-time features buy.

## 2. Goals

- For every active run of a project, build `SIMPLE` and `STRUCTURE` chunks from the run's stored content list and embed them in the active space. No parsing again, no model calls but embedding.
- Building is on demand, per project and level.
- `POST /api/v1/search` searches a baseline with `corpus: SIMPLE` or `corpus: STRUCTURE`; the live index (`ENRICHED`) stays the default.
- `POST /api/v1/search/evaluate` with `baselines: [SIMPLE, STRUCTURE]` adds their settings to the grid, so one report compares every level on the same questions, graded by the same rules.

## 3. L0: SIMPLE

What a typical simple RAG pipeline indexes from MinerU's output.

| Block | Indexed as |
|---|---|
| Titles, paragraphs, lists, contents pages, code, equations | Text as MinerU returned it (`ContentLists.loadOriginal`: no text-layer replacements), in every language of the document |
| Page headers, footers, page numbers, margin text, page footnotes | Left out, as MinerU's own Markdown leaves them out |
| Tables | MinerU's grid per part as Markdown rows; pages MinerU left empty stay empty; parts on different pages stay separate |
| Images | Caption and footnote only |

**Chunking.** A sliding window over the blocks in reading order. Prose is cut into sentences; lists, tables and code into lines. A chunk is filled while its embedded text, header included, stays within `targetTokens` (400), a hard limit as in the usual splitters. Each chunk after the first starts with the last whole sentences or lines of the previous one, up to `overlapTokens` (60, 15% of the target). Headings are ordinary text and start nothing. Token counts use the space's tokenizer.

**Header.** The file name, the source metadata a simple pipeline attaches; left out when it would take more than half of a chunk. Embedded through the space's document template, so its vectors are comparable with GATA's.

**Grading data.** A SIMPLE chunk has no structure, so its printed page labels come from `StructuredDocument.pageLabel` of the same run, the source of the labels on L1 and the live index. They are never embedded or keyword-indexed. It has no section path, so a question graded by `sections` alone cannot be graded on L0 (section 7).

Using MinerU rather than a PDF's text layer makes L0 a generous baseline: many simple pipelines extract text with a PDF library and lose tables and reading order. The comparison therefore understates GATA's gain rather than overstating it.

## 4. L1: STRUCTURE

What GATA does without any model, built by the same code as step 400:

```java
ContentList list = contentLists.load(runPrefix);                       // with text-layer replacements (205): no model
Resolved resolved = resolver.forRun(runId, list);                      // the run's recorded extraction profile
StructuredDocument doc = StructureBuilder.build(list, resolved.conventions(),
        reviewedInputs.forDocument(documentId), languageFilters.forRun(runId));
ChunkSettings settings = ChunkSettings.of(resolved.conventions().profile().chunking(), budget);
List<BaselineDraft> drafts = StructureBaseline.chunk(doc, documentLine, settings, tokens); // Chunker with ChunkSources.NONE
```

- `ChunkSources.NONE`: no stored tables and no image descriptions, so tables are MinerU's grids as `MarkdownRenderer` writes them (joined across pages by the structure, not re-read or normalized), and figures get no FIGURE chunk; their captions stay in the text.
- **Decisions:** of `gata_split_word_decisions` and `gata_spacing_decisions`, the project's `REVIEWER` rows only (`ReviewedRepairInputs`). `MODEL` rows come from the chat model and belong to L2. The dictionary, the project's words, the vocabulary rules and the letter-spacing repair stay.
- **Language filter:** the run's, as in step 400. It calls no LLM, and without it the L1 to L2 step would also count the text it drops.
- Every chunk is TEXT, so the baseline tables have no kind; `BaselineDraft` refuses any other.
- Chunk settings are the profile's own (overlap 0), so L1 to L2 differs only by model output.
- No context lines: the header is step 400's, without step 500's line.
- Sections and page labels come from the structure itself, so every question is gradable on L1.

`Chunker.VERSION` and the profile version are recorded with the build, so a chunker change makes L1 stale.

## 5. Schema (`V1_29__baseline_index.sql`)

```sql
CREATE TABLE gata_baseline_chunks (
    id               UUID PRIMARY KEY DEFAULT uuidv7(),
    ingestion_run_id UUID NOT NULL REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    level            VARCHAR(10) NOT NULL,              -- SIMPLE, STRUCTURE
    project_id       UUID NOT NULL,                      -- set by trigger from the run, as gata_chunks
    document_id      UUID NOT NULL,
    ordinal          INTEGER NOT NULL,
    section_path     TEXT NOT NULL DEFAULT '',           -- empty for SIMPLE
    header           TEXT NOT NULL,
    text             TEXT NOT NULL,
    token_count      INTEGER NOT NULL,
    first_page_idx   INTEGER NOT NULL,
    last_page_idx    INTEGER NOT NULL,
    page_labels      TEXT[] NOT NULL DEFAULT '{}',
    element_indexes  INTEGER[] NOT NULL DEFAULT '{}',
    embed_sha256     CHAR(64) NOT NULL,
    tsv              TSVECTOR GENERATED ALWAYS AS (to_tsvector('english', gata_chunk_embed_text(header, text))) STORED,
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_baseline_chunks_ordinal_uk UNIQUE (ingestion_run_id, level, ordinal),
    CONSTRAINT gata_baseline_chunks_level_ck CHECK (level IN ('SIMPLE', 'STRUCTURE'))
);
CREATE INDEX gata_baseline_chunks_project_ix ON gata_baseline_chunks (project_id, level);
CREATE INDEX gata_baseline_chunks_tsv_ix ON gata_baseline_chunks USING gin (tsv);
CREATE INDEX gata_baseline_chunks_trgm_ix ON gata_baseline_chunks USING gin (text gin_trgm_ops);
CREATE INDEX gata_baseline_chunks_reuse_ix ON gata_baseline_chunks (document_id, embed_sha256);

CREATE TABLE gata_baseline_embeddings (
    space_id  SMALLINT NOT NULL REFERENCES gata_embedding_spaces (id) ON DELETE CASCADE,
    chunk_id  UUID NOT NULL REFERENCES gata_baseline_chunks (id) ON DELETE CASCADE,
    embedding vector NOT NULL,
    created   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (space_id, chunk_id)
);
CREATE INDEX gata_baseline_embeddings_chunk_ix ON gata_baseline_embeddings (chunk_id);

CREATE TABLE gata_baseline_builds (
    ingestion_run_id UUID NOT NULL REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    level            VARCHAR(10) NOT NULL,
    space_id         SMALLINT NOT NULL REFERENCES gata_embedding_spaces (id) ON DELETE CASCADE,
    builder_version  VARCHAR(40) NOT NULL,    -- SIMPLE: SimpleChunker.VERSION; STRUCTURE: Chunker.VERSION
    settings         JSONB NOT NULL,          -- SIMPLE: target, overlap; STRUCTURE: profile id and version
    chunks           INTEGER NOT NULL,
    embedded         INTEGER NOT NULL,
    reused           INTEGER NOT NULL,
    input_tokens     BIGINT NOT NULL,
    built_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (ingestion_run_id, level, space_id)
);
```

Comments on every table and column, the dimension trigger on `gata_baseline_embeddings`, and the fill trigger for `project_id` and `document_id`, as for `gata_chunks`; `embed_sha256` is checked against the embedded text. Rows go with their run, so purging a document or an old run removes its baselines. `level` is the catalogued enum `baselineLevel`, which `CodedValueVerifier` compares with both checks at startup.

**No HNSW index.** Baselines are searched by an exact scan over the project's rows of one level (`ORDER BY embedding <=> :q LIMIT n`), joined to `gata_documents.active_run_id` for active runs. A project of tens of thousands of chunks scans in milliseconds, an approximate index would add per-space index management for tables used only in evaluations, and exact results remove one difference between the indexes being compared. A per-space partial HNSW index is added as for `gata_chunk_embeddings` if a large project makes the scan slow.

## 6. Building

- `SimpleChunker` (pure): `ContentList` → `List<BaselineDraft>`, section 3. Unit tested on content lists built in the test.
- `StructureBaseline` (pure): step 400's `Chunker` with `ChunkSources.NONE`, mapping `ChunkDraft` to `BaselineDraft`. `ReviewedRepairInputs` and `ReviewerDecisionRepository` give the structure its inputs.
- `BaselineIndexer`: a run's structure, built once for both levels (SIMPLE takes its page labels from it), and each level's drafts with their `BaselineRecipe` (builder version and settings).
- `BaselineBuildService`: finds the levels of the project's active runs that are missing or stale, runs the ACTIVE space's canary check (recorded with context `BACKFILL`), then builds them one by one: embeds the texts through `EmbeddingService` with the space's document template, and replaces the run's rows of that level and its build row in one transaction. A vector of the same `embed_sha256` already stored for the document's baselines is copied rather than embedded, and a text that repeats is embedded once.
- **Stale:** built with another builder version, other settings, another profile version or in another space than the ACTIVE one, or before the run last finished. The last rule covers refreshes, which keep the run's id but can change its text or profile. Rebuilding unchanged text calls no model.
- **Embedding space:** always the ACTIVE one, which must be the configured model's (409 otherwise).
- One build per project at a time, across instances: `BaselineLock`, a Postgres advisory lock held on a connection of its own for the length of the build. A second build or a delete while one runs is 409. The build runs on a virtual thread; the request returns 202.
- **Problems:** a run or level that cannot be built is reported and the others go on. An embedding server that goes down, or a shutdown, stops the build; what is stored stays, and the next request builds the rest. A run refreshed during its build is not stored.
- Uploaded images and runs being refreshed get no baseline and are named in the status with the reason.

Endpoints (project `WRITE` to build or delete, `READ` for status):

```
POST   /api/v1/projects/{projectId}/baseline?levels=SIMPLE,STRUCTURE    202 {"runs": 15, "toBuild": {"SIMPLE": 15, "STRUCTURE": 15}}
GET    /api/v1/projects/{projectId}/baseline                            building or not, the last build's progress and problems, and per run and level: builtAt, chunks, version, settings, space, stale and why
DELETE /api/v1/projects/{projectId}/baseline?levels=SIMPLE              204, removes the project's rows of those levels
```

`levels` left out means every level; an empty `levels=` is 400. The last build's progress and problems are kept in memory by the instance that ran it; what is built comes from the database.

Configuration:

```yaml
gata:
  baseline:
    simple:
      target-tokens: 400      # header included; lowered to the embedding model's budget
      overlap-tokens: 60      # 15% of the target
```

Texts per embedding request: `gata.llm.embedding.batch-size`, as for step 700.

## 7. Search and evaluation

**Search.** `SearchRequest.corpus`: `ENRICHED` (default), `SIMPLE`, `STRUCTURE` (enum `Corpus`, catalogued as `searchCorpus`). `SearchService.search(query, corpus)` embeds the query as for the live index and hands the vectors to `BaselineSearch`:

- **Content:** `BaselineSearchRepository.content`, an exact scan with the live search's distance and cast (`EmbeddingSpace.searchCast`).
- **Keywords:** the full-text and code matching of `ChunkSearchRepository.keyword`, over `gata_baseline_chunks` of the level.
- **Questions:** never searched. The result reports `questionWeight` and `maxQuestions` as 0, whatever the request gave.
- **Fusion:** the same `Ranking.rank`. Hits have kind TEXT, the baseline's section path and no images.
- **Gaps:** the result's `baselineGaps` names every document whose baseline is missing or out of date, with the reason; uploaded images are always among them. A project with documents but nothing of the level to search in the ACTIVE space is 409 (`SearchException.NotBuilt`), naming the request that builds it. KEYWORD needs no vectors, so it searches a baseline of any space.

**Evaluation.** `EvaluationSet.baselines` (`@Nullable List<BaselineLevel>`, default none). Each level adds `<LEVEL> VECTOR`, `<LEVEL> KEYWORD` and `<LEVEL> HYBRID` for the modes of the set. Each question is embedded once, and every index is read with the same vectors at the same candidate depth. The report adds:

- `comparable` and `notComparable`: ids of the questions every index in the report can be graded on, and of the others. A question graded by `sections` alone is gradable on STRUCTURE and the live index but not on SIMPLE.
- `comparableSummary`: every setting over the comparable questions, so all levels share one denominator. With SIMPLE in the report no index is graded by `sections` there: a question with pages and sections would otherwise be answered in two ways on the live index and one way on SIMPLE, and the difference would count as retrieval.
- Per question, `comparableRank`: each setting's first relevant rank by that grading, so gained and lost questions can be read level by level. `firstRelevant` and `top` also cover the baseline settings, graded by the whole expectation.
- `context.baselineGaps`: per level, the documents it lacks or holds out of date, with the reason. A missing document lowers a baseline's scores for a reason that is not retrieval.

`summary` and `groups` are the live index's, over every question. Without `baselines` the added fields are empty.

A requested level with nothing to search in the ACTIVE space is 409 before the first question, naming `POST /projects/{id}/baseline?levels=...`. A project's stored evaluation set never has baselines: they are not released.

## 8. Stages

Each stage builds, passes its tests, and leaves the pipeline working.

### Stage 1: schema and the two builders (built; build and tests on Windows pending)

| File (package `net.peaxy.gata.intake.baseline`) | Content |
|---|---|
| `V1_29__baseline_index.sql` | Section 5. Runs twice |
| `BaselineLevel` | `SIMPLE`, `STRUCTURE`; catalogued as `baselineLevel` |
| `BaselineDraft` | A chunk before it is stored; refuses chunks made from model output |
| `BaselineProperties`, `BaselineConfig` | `gata.baseline.simple.*`, with defaults in the code |
| `SimpleChunker` | L0, section 3 |
| `StructureBaseline` | L1, section 4 |
| `ReviewedRepairInputs`, `ReviewerDecisionRepository` | Step 400's repair inputs without the chat model's decisions |
| `SimpleChunkerTest`, `StructureBaselineTest`, `ReviewedRepairInputsTest`, `BaselineMigrationTest` | The rules of sections 3 to 5 |

- New files only.
- Checked here: compiled on Java 21 with stand-ins for Spring, JUnit, the content-list types and `Chunker`; `SimpleChunkerTest` and `StructureBaselineTest` pass against those stand-ins; the migration run twice on Postgres 16 with a stand-in for `vector`, its checks, triggers, cascades and the reviewer queries exercised. Not run here: Maven, Spring, Java 25, pgvector, the real `Chunker`.
- Done when `mvn test -pl gata-intake -am` passes and startup logs the coded values matching their checks.

### Stage 2: building (built; build and tests on Windows pending)

| File (package `net.peaxy.gata.intake.baseline` unless named) | Content |
|---|---|
| `BaselineController`, `BaselineException`, `BaselineExceptionHandler` | The three endpoints and their problem details |
| `BaselineBuildService`, `BaselineStatus` | What to build, the build itself, status and report |
| `BaselineIndexer`, `BaselineRecipe` | A run's drafts per level, and what they were made with |
| `BaselineRepository`, `BaselineRun`, `BaselineBuild` | Active runs, stored builds, replacing a level; when a build is stale |
| `BaselineLock` | One build per project |
| `chunking.DocumentLine` | Step 400's document line for other packages |
| `BaselineBuildTest`, `BaselineBuildServiceTest`, `BaselineIndexerTest` | Staleness, reuse, batching, problems, refusals; SIMPLE's page labels are the structure's |
| `BaselineRepositoryTest` (tag `integration`) | The SQL and the lock against the stack |
| `security.web.BaselineAccessTest` | Every kind of key, `levels`, the 409 |

- New files only; no migration.
- Checked here: compiled on Java 21 with stand-ins; `BaselineBuildTest`, `BaselineBuildServiceTest` and `BaselineIndexerTest` pass against them; the repository's statements and the lock run on Postgres 16 with a stand-in for `vector` (replacing a level of 3,000 chunks at 1,024 dimensions takes about 2 s). Not run here: Maven, Spring, Java 25, pgvector, `BaselineRepositoryTest`, `BaselineAccessTest`.
- Done when `mvn test -pl gata-intake -am` and, against the stack, `BaselineRepositoryTest` pass, and a build of the Peterbilt Trucks project finishes without problems.

### Stage 3: search (built; build and tests on Windows pending)

| File (package `net.peaxy.gata.intake.search` unless named) | Content |
|---|---|
| `Corpus` | The index a search reads, with its baseline level |
| `BaselineSearch`, `BaselineSearchRepository` | A baseline's candidate lists, gaps and chunk details |
| `SearchService` | `search(query, corpus)`; `embed` gives one query vector per instruction for any corpus; `SearchResult` has `corpus` and `baselineGaps` |
| `SearchController`, `SearchException`, `SearchExceptionHandler` | `corpus` in the request; `NotBuilt` as 409 |
| `BaselineSearchTest`, `SearchCorpusTest` | Gaps and refusals; the lists each mode reads; no questions, no live index |
| `BaselineSearchRepositoryTest` (tag `integration`) | Level, projects, active runs, stemming and codes against the stack |
| `security.web.SearchCorpusAccessTest` | `corpus` in the request, foreign projects, 400 and 409 |

- `SearchController`, `SearchException`, `SearchExceptionHandler` and `SearchService` change in place; the rest is new. No migration.
- Checked here: compiled on Java 21 with stand-ins; `BaselineSearchTest` and `SearchCorpusTest` pass against them; the statements run on Postgres 16 with a stand-in for `vector` and its distance. Not run here: Maven, Spring, Java 25, pgvector, `BaselineSearchRepositoryTest`, `SearchCorpusAccessTest`.
- Done when `mvn test -pl gata-intake -am` and, against the stack, `BaselineSearchRepositoryTest` pass, and the same query answers on all three corpora of the Peterbilt Trucks project.

### Stage 4: evaluation (built; build and tests on Windows pending)

| File (package `net.peaxy.gata.intake.search` unless named) | Content |
|---|---|
| `EvaluationSet` | `baselines`; `Expect.withoutSections` |
| `EvaluationService` | The baseline settings, the comparable questions and their summary, the gaps |
| `SearchService` | `Retrievals.query` hands on a question's vectors; `baselineGaps`, `retrieveBaseline`, `baselineDetails` |
| `EvaluationBaselinesTest` | One denominator, the same grading, one embedding per question, refusal, reports without baselines |
| `EvaluationSetBaselinesTest` | `baselines` in YAML and JSON |
| `claude/scripts/proposal-eval.ps1` | `-Baselines SIMPLE,STRUCTURE`: L0 to L4 over the comparable questions, the questions gained and lost in the top 5 between the first and last level, and a warning per level with gaps |
| `claude/scripts/proposal-questions.yaml` | How to write expectations every index can be graded on |

- `EvaluationSet`, `EvaluationService` and `SearchService` change in place; the tests are new. No migration.
- Checked here: compiled on Java 21 with stand-ins; `EvaluationBaselinesTest` passes against them through the real `SearchService`; the script run on PowerShell 7.4 against a stand-in server. Not run here: Maven, Spring, Java 25, Jackson, `EvaluationSetBaselinesTest`, Windows PowerShell 5.1.
- Done when `mvn test -pl gata-intake -am` passes and the script prints L0 to L4 for the Peterbilt Trucks project.

### Stage 5: docs

- `claude/chunking.md`: a "Baseline indexes" section with the level table and sections 3 and 4.
- `claude/dev-runbook.md`: building baselines and evaluating by level.
- `claude/enums.md`: `baselineLevel`, `searchCorpus`.
- `claude/tenancy-readiness.md`: the baseline tables are project data and never released.
- `release-format.md`: unchanged; the export reads `gata_chunks` only.

## 9. Done when

- On the Peterbilt Trucks project (15 documents): `POST /projects/{id}/baseline` builds both levels for every MinerU run, the status shows chunks, version and space per run and level, and a second build changes nothing.
- The hand-written evaluation set with `baselines: [SIMPLE, STRUCTURE]` reports L0 to L4 over the same comparable questions, with each question's first relevant rank at every level.
- Re-ingesting a document leaves its new run without baselines, and refreshing a run makes its baselines stale, until the next build.

## 10. Decisions

- **On demand, not a pipeline step.** Baselines are for measuring; building them on every run would add embedding work for data no user searches.
- **Same embedding space at every level.** The comparison is about what is indexed, not the model.
- **L0 overlap 15%, L1 the profile's own settings.** L0 imitates a typical pipeline; L1 differs from the live index only by model output, so L1 to L2 measures the model steps alone.
- **Text-layer replacements (205) in L1, not L0.** They are deterministic GATA processing, not MinerU output.
- **The model's split-word and spacing decisions in L2.** They are chat-model output, even though step 400 applies them.
- **Language filter in L1, not L0.** It calls no LLM, and a simple pipeline has none.
- **Contents pages in L0, not L1.** MinerU's Markdown has them and a simple pipeline indexes them; GATA's profiles exclude them.
- **When to measure.** After the documents' last re-run and any change of extraction profile: both change the chunks of L1 to L4.
