# Baseline search

A second, unenriched index of the same documents, built from what MinerU returned and nothing else, so retrieval can be measured with and without GATA's enrichment on the same questions. It is for evaluation: it is never released, never shown to GATA-CHAT, and searched only when a request asks for it.

## 1. Goals

- For every active run of a project, build **baseline chunks** from the run's stored content list: the text a typical pipeline would index from MinerU's output, cut into fixed-size pieces, embedded in the active embedding space.
- No parsing again and no model calls except embedding. Building is on demand, per project.
- `POST /api/v1/search` searches it with `corpus: BASELINE`; the enriched index stays the default.
- `POST /api/v1/search/evaluate` with `baseline: true` adds baseline settings to the grid, so one report compares baseline and GATA on the same questions, graded by the same rules.

## 2. What the baseline holds

What a pipeline gets by indexing MinerU's output as it comes, the way MinerU's own Markdown does:

| Block | Baseline | GATA (for comparison) |
|---|---|---|
| Titles, paragraphs, lists, code, equations | Text as MinerU returned it | Same text, repaired (split words, letter spacing), placed in sections |
| Page headers, footers, page numbers | Left out, as MinerU's Markdown leaves them out | Left out; printed page labels read from them |
| Tables | MinerU's grid as rows of text, per page as MinerU split it; pages MinerU left empty stay empty | Classified, re-read (310), joined across pages, normalized, described (320) |
| Images | Caption and footnote only | Vision description (300), linked to drawing tables |
| Admonitions | Wherever the cut falls | Kept with their step |

**Chunking.** Blocks in reading order, packed greedily to `targetTokens` (400, GATA's own default, so the comparison is about content and not chunk size) without passing `maxTokens` (800); a block longer than that is split at sentence boundaries with `TextSplitter`. Headings are ordinary text: no section boundaries. `overlapTokens` 0 by default. Token counts use the space's tokenizer, as GATA's chunks do.

**Header.** The document's file name only, the source metadata a typical pipeline adds. Embedded through the space's document template, so the vectors are comparable with GATA's.

**Grading data.** `page_labels` are copied from GATA's chunks of the same run (page index to printed label, from chunks on a single page), so `pages: ["6-11"]` grades both indexes the same way. They are never embedded or keyword-indexed. A baseline chunk has no section path, so a question graded by `sections` alone cannot be graded on the baseline (section 5).

## 3. Schema (`V1_xx__baseline_index.sql`, next free number)

```sql
CREATE TABLE gata_baseline_chunks (
    id               UUID PRIMARY KEY DEFAULT uuidv7(),
    ingestion_run_id UUID NOT NULL REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    project_id       UUID NOT NULL,          -- set by trigger from the run, as gata_chunks
    document_id      UUID NOT NULL,
    ordinal          INTEGER NOT NULL,
    header           TEXT NOT NULL,
    text             TEXT NOT NULL,
    token_count      INTEGER NOT NULL,
    first_page_idx   INTEGER NOT NULL,
    last_page_idx    INTEGER NOT NULL,
    page_labels      TEXT[] NOT NULL DEFAULT '{}',   -- grading only
    element_indexes  INTEGER[] NOT NULL DEFAULT '{}',
    embed_sha256     CHAR(64) NOT NULL,
    builder_version  VARCHAR(20) NOT NULL,
    tsv              TSVECTOR GENERATED ALWAYS AS (to_tsvector('english', gata_chunk_embed_text(header, text))) STORED,
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_baseline_chunks_ordinal_uk UNIQUE (ingestion_run_id, ordinal)
);
CREATE INDEX gata_baseline_chunks_project_ix ON gata_baseline_chunks (project_id);
CREATE INDEX gata_baseline_chunks_tsv_ix ON gata_baseline_chunks USING gin (tsv);
CREATE INDEX gata_baseline_chunks_trgm_ix ON gata_baseline_chunks USING gin (text gin_trgm_ops);

CREATE TABLE gata_baseline_embeddings (
    space_id  SMALLINT NOT NULL REFERENCES gata_embedding_spaces (id) ON DELETE CASCADE,
    chunk_id  UUID NOT NULL REFERENCES gata_baseline_chunks (id) ON DELETE CASCADE,
    embedding vector NOT NULL,
    PRIMARY KEY (space_id, chunk_id)
);
CREATE INDEX gata_baseline_embeddings_chunk_ix ON gata_baseline_embeddings (chunk_id);

CREATE TABLE gata_baseline_builds (
    ingestion_run_id UUID NOT NULL REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    space_id         SMALLINT NOT NULL REFERENCES gata_embedding_spaces (id) ON DELETE CASCADE,
    builder_version  VARCHAR(20) NOT NULL,
    settings         JSONB NOT NULL,          -- targetTokens, maxTokens, overlapTokens
    chunks           INTEGER NOT NULL,
    input_tokens     BIGINT NOT NULL,
    built_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (ingestion_run_id, space_id)
);
```

Comments on every table and column, the dimension trigger on `gata_baseline_embeddings`, and the fill trigger for `project_id` and `document_id`, as for `gata_chunks`. Rows go with their run, so purging a document or an old run removes its baseline.

**No HNSW index.** The baseline is searched by an exact scan over the project's rows (`ORDER BY embedding <=> :q LIMIT n` with `project_id = ANY (...)`), joined to `gata_documents.active_run_id` for active runs. A project of tens of thousands of chunks scans in milliseconds; an approximate index would add index management per space for a table used only in evaluations, and exact results remove one difference between the two indexes. If a large project makes it slow, a per-space partial HNSW index is added as for `gata_chunk_embeddings`.

## 4. Building

- `BaselineChunker` (pure): `ContentList` → `List<BaselineDraft>` with the rules of section 2. Takes a `TokenCounter` and the settings. Unit tested on content lists built in the test.
- `BaselineBuildService`: for each active run of the project whose build is missing, has another `builder_version`, other settings, or another space: load the content list (`ContentLists.load`), build drafts, copy page labels from the run's chunks, run the space's canary check (as step 700 does), embed in batches through `EmbeddingService` with the space's document template, and replace the run's baseline rows and build row in one transaction. A vector of the same `embed_sha256` already stored for the document's baseline is copied, as step 700 does for chunks.
- One build per project at a time: `pg_try_advisory_lock` on the project id, held by the build. A second request while one runs is 409. Runs on a virtual thread; the request returns 202.
- Runs with no content list (an uploaded image) get no baseline chunks and are named in the status; there is nothing MinerU returned to index.

Endpoints (project `WRITE` to build or delete, `READ` to read status):

```
POST   /api/v1/projects/{projectId}/baseline          202 {"runs": 15, "toBuild": 15}
GET    /api/v1/projects/{projectId}/baseline          per run: built_at, chunks, builder_version, space, stale; building now or not
DELETE /api/v1/projects/{projectId}/baseline          204, removes the project's baseline rows
```

Configuration:

```yaml
gata:
  baseline:
    target-tokens: 400
    max-tokens: 800
    overlap-tokens: 0
    embed-batch-size: 32
```

## 5. Search and evaluation

**Search.** `SearchRequest.corpus` (`ENRICHED` default, `BASELINE`). With `BASELINE`, `BaselineSearchRepository` supplies the content list (exact scan) and the keyword list (the same full-text and code matching as `ChunkSearchRepository.keyword`, over `gata_baseline_chunks`); questions are never searched (`questionWeight` forced to 0). Fusion is the same `Ranking.rank`. Hits use the same `SearchHit` with kind `BASELINE`, empty section path and no images.

**Evaluation.** `EvaluationSet.baseline` (`@Nullable Boolean`, default false). When true, the grid gains `BASELINE VECTOR`, `BASELINE KEYWORD` and `BASELINE HYBRID`, one per mode in the set; each question is embedded once and both indexes are read with the same vector. The report adds:

- `comparable`: the questions both indexes can grade (any `pages` or `contains`); a question graded by `sections` alone is listed in `notComparable` and left out of the baseline settings' scores.
- The summary of every setting over the comparable questions, so baseline and GATA rows are over the same denominator.
- Per question, the baseline's first relevant rank next to GATA's, so gained and lost questions can be read.

A project without a built baseline is 409 naming `POST /projects/{id}/baseline`; a baseline built in another space than the active one is 409 too.

## 6. Stages

Each stage builds, passes its tests, and leaves the pipeline working.

### Stage 1: schema and chunker

- The migration of section 3, run twice on Postgres.
- `BaselineChunker`, `BaselineDraft`, `BaselineProperties`.
- Tests: page furniture left out; a table as MinerU's rows, one piece per MinerU page; an image as its caption only; packing to the target without passing the maximum; a long paragraph split at sentences; headings do not start a chunk; page range and element indexes of each draft; the embed text is the file name and the text.

### Stage 2: building

- `BaselineBuildService`, `BaselineRepository` (JdbcClient), `BaselineController`, the advisory lock.
- Tests: a run is rebuilt when the builder version, settings or space change and skipped otherwise; page labels copied from single-page chunks; a second build while one runs is 409; a run without a content list is reported, not failed; vectors reused by hash.

### Stage 3: search

- `SearchRequest.corpus`, `BaselineSearchRepository`, `SearchService` routing.
- Tests: `BASELINE` never searches questions; inactive runs are not returned; keyword matching of codes; the exact scan with a project filter returns only that project's rows.

### Stage 4: evaluation

- `EvaluationSet.baseline`, the extra settings, `comparable` and `notComparable`, per-question baseline ranks.
- `claude/scripts/proposal-eval.ps1`: `-Baseline` switch, and the comparison table led by `BASELINE VECTOR` against `HYBRID w0.9 q10`.
- Tests: a sections-only question is not comparable and is left out of every summary that compares; both indexes graded by the same `Relevance` rules; 409 without a baseline.

### Stage 5: docs

- `claude/chunking.md`: a "Baseline index" section with section 2's table.
- `claude/dev-runbook.md`: building and evaluating a baseline.
- `claude/tenancy-readiness.md`: the baseline tables are project data and never released.
- `release-format.md`: unchanged; the export reads `gata_chunks` only.

## 7. Done when

- On the Peterbilt Trucks project (15 documents): `POST /projects/{id}/baseline` builds every MinerU run, the status shows chunks and the space per run, and a second build changes nothing.
- The hand-written evaluation set with `baseline: true` reports `BASELINE VECTOR`, `BASELINE HYBRID`, `VECTOR w0` and `HYBRID w0.9 q10` over the same comparable questions, with each question's rank in both indexes.
- Re-ingesting a document makes its old baseline stale (its run is no longer active) until the next build.

## 8. Decisions

- **On demand, not a pipeline step.** The baseline is for measuring; building it on every run would double embedding work for data no user searches.
- **Same embedding space and chunk size as GATA.** The comparison is about what is indexed, not about the model or chunk length.
- **Open:** overlap for the baseline (0, or about 15% as many pipelines use); whether to add a second baseline level later with GATA's structure-aware chunking but none of the model steps (300, 310, 320, 500, 600), which would split the gain between structure and model enrichment.
