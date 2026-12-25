# Chunking and vector storage

How GATA turns a structured document into retrieval chunks (step 400, `chunk`) and stores their vectors (step 700, `embed`). Packages `net.peaxy.gata.intake.chunking` and `net.peaxy.gata.intake.embedding`; the embedding spec, query spec, canaries and `EmbeddingClient` are in `net.peaxy.gata.core.embedding`, and fusion (`Rrf`, `Ranking`) in `net.peaxy.gata.core.search` (`claude/modules.md`).

What happens to the text before and around packing (split-word repair, section names, the section tree, cross-references, and step 500's context lines) is in `claude/chunk-quality.md`.

Chunks hold no model-specific data: they are text, location, and a full-text vector. Embeddings live in a separate table keyed by **embedding space**, so the model can change without re-parsing or re-chunking, and pgvector's index limits never shape the chunk schema.

## Embedding spaces

A space is one embedding setup. Vectors from different spaces are never compared. A RAG application may search several projects at once, so one space is `ACTIVE` for the whole instance, not one per project. The space in use is `qwen3-emb-0.6b-d1024`: Qwen3-Embedding-0.6B, 1024 dimensions, served by vLLM.

### Identity

GATA-IN stores document vectors and GATA-CHAT embeds queries against them, so both must agree on how vectors are made. A space has three parts:

- **Fingerprint.** SHA-256 of the canonical text of `EmbeddingSpec`: spec version, model id (`Qwen/Qwen3-Embedding-0.6B`), model revision (the Hugging Face commit), dimension, pooling (`LAST_TOKEN`), normalization, distance (`COSINE`), document template (`{text}`), and the SHA-256 of `tokenizer.json`. Everything that shapes a stored vector, and nothing else. The canonical text is written field by field in a fixed order, not serialized, so a library upgrade cannot change a fingerprint.
- **Query spec.** The query template (`Instruct: {instruction}\nQuery:{query}`) and instruction, with their own SHA-256. Qwen3-Embedding takes a one-sentence task instruction on queries and none on documents, so the instruction can change without re-embedding anything; it is versioned by its hash, not by the fingerprint.
- **Canaries.** 16 fixed texts (10 document texts from real chunks, 6 queries through the query spec) with their reference vectors, stored at registration. A check embeds them again and passes when every cosine is at least `min_canary_cosine` (0.999). Names and fingerprints cannot prove a server returns the same vectors; a different weights file, a quantized build, or a vLLM upgrade changes the numbers without changing a name. The check measures it.

Checks run when GATA-IN starts, at the start of every step 700 attempt and backfill, and in GATA-CHAT when it loads a release or starts. A failed check fails step 700 at once, naming the lowest cosine; step 700 is required, so the run is FAILED. An unreachable server is a Retry. Every check is recorded in `gata_embedding_checks`.

Vectors are compared by cosine, never by equality or hash: bf16 results vary slightly with batch makeup.

### gata_embedding_spaces

| Column | Meaning |
|---|---|
| `id` | `SMALLINT`; appears as a literal in index names and search SQL |
| `name` | Readable label for logs and releases, `qwen3-emb-0.6b-d1024` |
| `fingerprint` | SHA-256 of `spec`; unique |
| `spec_version`, `spec` | Version and canonical text of `EmbeddingSpec` |
| `model_id`, `model_revision`, `dimension`, `pooling`, `normalized`, `distance`, `document_template`, `tokenizer_sha256` | The spec's fields, for queries |
| `query_template`, `query_instruction`, `query_sha256` | The query spec |
| `max_input_tokens` | The server's input limit (vLLM `max_model_len`, 8,192) |
| `special_tokens` | Tokens the model adds to every input (1: end of text) |
| `index_precision` | `halfvec` or `vector`: the type the HNSW index casts to |
| `hnsw_m`, `hnsw_ef_construction` | Index build settings (16, 64) |
| `min_canary_cosine` | Lowest cosine a canary check accepts |
| `status` | `BUILDING`, `ACTIVE`, or `RETIRED`; at most one `ACTIVE` |

`gata_embedding_canaries` holds the canaries (`space_id`, `canary_no`, `role`, `text`, `query_sha256`, `embedding`); `gata_embedding_checks` the check history (time, URL, served name, build, lowest cosine, passed, context).

**Index precision.** pgvector indexes `vector` up to 2,000 dimensions and `halfvec` up to 4,000. Vectors are stored at full precision in an untyped `vector` column; the index casts them. `halfvec` is the default at every dimension: it halves the index's memory, and the loss in search quality is negligible for cosine distance. A space over 4,000 dimensions cannot be indexed and is refused.

**Registration.** At startup `EmbeddingSpaceService` builds the spec from `gata.llm.embedding.*` and compares its fingerprint with the `ACTIVE` space. Same fingerprint: a canary check runs. No space: the configuration is registered as `ACTIVE`. A different fingerprint: it is registered as `BUILDING` and logged; switching is an explicit API call (see *Changing the embedding model*). A changed query instruction updates the space's query spec and its query canaries. Registering stores the canaries and creates the space's two indexes, one per variant, with `CREATE INDEX CONCURRENTLY IF NOT EXISTS` outside a transaction, because the dimension is only known then:

```sql
CREATE INDEX CONCURRENTLY IF NOT EXISTS gata_chunk_embeddings_s1_content_hnsw
    ON gata_chunk_embeddings USING hnsw ((embedding::halfvec(1024)) halfvec_cosine_ops)
    WITH (m = 16, ef_construction = 64)
    WHERE space_id = 1 AND active AND variant = 'CONTENT';

CREATE INDEX CONCURRENTLY IF NOT EXISTS gata_chunk_embeddings_s1_question_hnsw
    ON gata_chunk_embeddings USING hnsw ((embedding::halfvec(1024)) halfvec_cosine_ops)
    WITH (m = 16, ef_construction = 64)
    WHERE space_id = 1 AND active AND variant = 'QUESTION';
```

With 10 questions per chunk, content is one vector in eleven. One index over both would make a content search walk about eleven times as many entries to find its `k`; two indexes hold the same rows in total and each search reads only its own. A space's `index_valid` is true only when both are valid. At startup both are built for every space that receives vectors.

Flyway creates the tables; the service creates and drops the per-space indexes.

## Token budget

A chunk's embedded text is its header plus its body, and must fit the model's input:

```
budget = space.max_input_tokens − space.special_tokens − tokens(document template without {text})
effectiveMax = min(profile.chunking.maxTokens, budget)
```

For `qwen3-emb-0.6b-d1024` the budget is 8,191, far above any useful chunk size, so `maxTokens` is set by retrieval quality: a large chunk's vector blurs what it is about. The server rejects longer input with HTTP 400; GATA never asks it to truncate, so a chunk that does not fit fails instead of losing its end.

A profile is rejected when it is saved if its `maxTokens` exceeds the budget of the `ACTIVE` space, or of a `BUILDING` one. The chunker applies `effectiveMax` regardless.

**Counting.** `TokenCounter` loads the space's `tokenizer.json` with the DJL HuggingFace tokenizer (`ai.djl.huggingface:tokenizers`), so counts are exact and need neither the network nor the embedding server. Without a tokenizer file it estimates one token per 2.5 characters. That is deliberately pessimistic: technical text full of part numbers and codes ("MS51957-28") splits into many tokens. Every chunk's count is checked against `effectiveMax` before it is stored; a chunk over it is split again.

## Chunks (step 400)

`ChunkingStepHandler` builds the structure with the run's extraction profile, reads stored tables (step 320) and image descriptions (step 300), and writes the run's chunks, with the run's section tree, split words and cross-references (`claude/chunk-quality.md`). Chunking needs no model, so every attempt deletes the run's chunks and writes them again. An uploaded image has no structure and is chunked from its description (*Uploaded images*).

### Packing

The input is the `StructuredDocument` section tree. A document without recognized headings is one root section, so the same rules apply to every profile.

1. **Sections are boundaries.** Each section's own units are packed on their own, before its children. A chunk never holds units of two sections, except as in rule 6.
2. **Groups are atomic.** Units are first joined into groups that must stay together:
   - an admonition with the unit after it (it applies to that step);
   - a paragraph ending in ":" with the list or first procedure step after it;
   - a caption with its table or figure.
3. **Filling.** Groups are added to the open chunk while the chunk is under `targetTokens` and the group still fits under `effectiveMax`; otherwise the chunk is closed and a new one opened.
   ```java
   for (Group g : groups(section.units())) {
       int t = tokens.count(g.text());
       if (t > effectiveMax) { flush(); out.addAll(split(g, effectiveMax)); continue; }
       if (!buf.isEmpty() && (bufTokens >= c.targetTokens() || bufTokens + t > effectiveMax)) flush();
       buf.add(g);
       bufTokens += t;
   }
   flush();
   ```
   The header's tokens count toward `effectiveMax`.
4. **Oversized groups.** A list is split between items. Prose is split at sentence boundaries (`BreakIterator.getSentenceInstance(Locale.ROOT)`), and a sentence longer than the limit at word boundaries. An admonition stays with the first part. Code blocks and equations are split only between lines. `overlapTokens` applies only here: the next part repeats whole sentences from the end of the previous one, up to that many tokens.
5. **Tables.** A `REAL_*` table with at most `tableInlineMaxRows` rows that fits the budget is placed inline as a GFM table. A larger one leaves a reference line in the flow ("Table 7-8 Platform Parts, rows 1-213: see table chunks") and its chunks come from `TableRowSerializer` and `DrawingTableSerializer`, which are given `effectiveMax` as their token limit. `LAYOUT` tables are placed as text by `LayoutText`.
6. **Small sections.** A leaf section whose content is under `minTokens` is joined with its next sibling under the same parent while the result fits `effectiveMax`. The chunk's breadcrumb is the parent's, and each joined section's heading opens its part of the body.
7. **Exclusions.** Units excluded by the profile (`NAVIGATION`, `REFERENCES`, `DECORATIVE_IMAGES`) are dropped before grouping.

### Header

Every chunk is embedded as `header + "\n\n" + text`. The header is the document line ("SG818-SZ-MMM-030 Platform Maintenance Manual") and the section breadcrumb ("CHAPTER 6 CORRECTIVE MAINTENANCE > 6-4 GENERAL PROCEDURES FOR CORRECTIVE MAINTENANCE > 6-4.3 Platform Maintenance Extension (PME) Installation - (Organizational)"). A chunk that says only "Torque to 45 in-lb" then matches a search for the assembly it belongs to.

**Document line** (`DocumentLine`). It says what the document is about, because the printed title often does not: the operator's manuals of five trucks all print "OPERATOR'S MANUAL".

1. The document's subject, when one is set: "Peterbilt Model 520: OPERATOR'S MANUAL".
2. Else, for a document without a printed id, the file name in words, without extension, upload number and separators: `1637661855_model_520_operators_manual.pdf` gives "model 520 operators manual". A single word, numbers only, or a UUID says nothing and is left out.
3. The printed id and title follow, unless they only repeat words already there. A title that holds every word of the file name stands alone.

`PUT /api/v1/documents/{documentId}/subject` with `{"subject": "Peterbilt Model 520"}` sets the subject (at most 200 characters), `DELETE` removes it, `GET` shows it. It applies the next time step 400 runs for the document. Step 400's details carry `documentLine`. The `STRUCTURE` baseline uses the same line; `SIMPLE` has the plain file name.

Table and drawing chunks already name their table, section, and pages, so their header is the document line only.

When context lines are on, step 500 adds one model-written sentence on its own line at the end of the header (`claude/chunk-quality.md`).

The header is stored apart from the text, so the retrieval application can show the text alone and the header once per group of results.

### Kinds

| Kind | Source |
|---|---|
| `TEXT` | Packed prose, lists, admonitions, inline tables, layout text, code, equations |
| `TABLE_DESCRIPTION` | First chunk of `TableRowSerializer`: name, purpose, summary, column meanings |
| `TABLE_ROWS` | Row chunks of `TableRowSerializer` |
| `DRAWING` | Chunks of `DrawingTableSerializer` |
| `FIGURE` | A figure's caption with its step 300 description and callouts, one chunk per figure; the caption line also stays in the text flow. An uploaded image's description |

### Uploaded images

A png or jpg upload skips MinerU: its step list is `{100,300,400,600,700,1000}`. Step 300 describes the file itself as element 0, and step 400 turns that description into the run's `FIGURE` chunk. For an image the description is the content, so step 300 is required there:

| Field | Value |
|---|---|
| `header` | The file name without its extension, after the document's subject when one is set. An image has no printed id, title, or breadcrumb |
| `text` | `Image`, then the step 300 title, description, text in the image, and callouts, written by `Chunker.figureText` exactly as for a document's figure, so an uploaded picture and the same picture in a manual match the same words |
| `section_no`, `section_path` | 0 and empty: the root of an empty section tree, stored in `gata_sections` like any run's |
| `element_indexes` | `{0}`, so `gata_chunk_images` links the chunk to the image as `DESCRIBES` and a hit brings the picture |
| `first_page_idx`, `last_page_idx`, `page_labels` | 0, 0, and empty: an image has no pages to cite |

A description longer than a chunk is split into several `FIGURE` chunks, each with `{0}`. An image step 300 skipped (`TOO_SMALL`), judged decorative, or failed to describe gets no chunk, as a document's figure would not; the step is done and its details say why (`noChunk`). A `FAILED` refresh from step 300 retries a failed description and runs step 400 again.

**Profile.** Step 600 reads its question settings from the run's extraction profile, so step 400 records one for an image run: the document's own profile, else the project's only candidate, else built-in `generic` (`ExtractionProfileResolver.forUploadedImage`, source `DEFAULT`). Scoring needs a content list, so a project with several candidates gets `generic` too. The profile's chunking rules size the chunk.

Step 600 (hypothetical questions) stores the questions each chunk answers in `gata_chunk_questions`, and step 700 embeds them as `QUESTION` vectors of the chunk; `claude/questions.md` describes both.

### gata_chunks

One row per chunk, keyed by `id` (UUIDv7), with `ingestion_run_id` (`ON DELETE CASCADE`), `project_id` and `document_id` (copied so search needs no joins), and:

| Column | Meaning |
|---|---|
| `ordinal` | Position in the document, from 1; neighbors are `ordinal ± 1` |
| `kind` | See *Kinds* |
| `section_no` | Position of the section in `StructuredDocument.sections()` (depth first); chunks of one section share it |
| `section_path` | Breadcrumb |
| `header`, `text` | What is embedded, in two parts |
| `token_count` | Tokens of header and text, by the space's tokenizer at chunking time |
| `first_page_idx`, `last_page_idx`, `page_labels` | Pages, 0-based and as printed |
| `element_indexes` | MinerU elements the chunk came from; `{0}` for an uploaded image |
| `table_id` | `gata_tables.id` for table and drawing chunks |
| `embed_sha256` | SHA-256 of `header + "\n\n" + text` |
| `chunker_version` | Version of the packing rules |
| `active` | True when the run is the document's active run |
| `tsv` | `tsvector GENERATED ALWAYS AS (to_tsvector('english', header \|\| ' ' \|\| text)) STORED` |

Indexes: GIN on `tsv` and a `pg_trgm` GIN on `text`, both `WHERE active`, for keyword search. Full-text search finds words; trigram search finds part numbers and codes that the English parser and embeddings both handle poorly.

## Embeddings (step 700)

`EmbeddingStepHandler` runs a canary check, then embeds every chunk of the run, and every question step 600 stored for them, into each space that is `ACTIVE` or `BUILDING`, in batches of `gata.llm.embedding.batch-size`, through the space's document template. Questions go through the document template too, not the query template: the query instruction belongs to the project and can change without re-embedding anything. Each returned vector is checked for length and finite values and normalized again, so a server that stops normalizing cannot change what is stored.

**Reuse.** Before calling the model, it copies the vector of any earlier chunk of the same document with the same `embed_sha256` in the same space, and of any earlier question with the same `question_sha256` in the same space, from any document: a vector depends only on its text and the space. A re-run of an unchanged document calls the model only for chunks and questions whose text changed. A refresh in ALL mode deletes the run's vectors stored before it was requested and embeds them again without reuse.

**Result.** The step reports its vectors as items, all OK: it finishes only when every chunk and question has its vector, so its result is never PARTIAL. Whatever an optional step before it left out (questions, context lines) is simply not there to embed.

### gata_chunk_embeddings

| Column | Meaning |
|---|---|
| `chunk_id` | `gata_chunks.id`, `ON DELETE CASCADE` |
| `space_id` | `gata_embedding_spaces.id` |
| `variant`, `variant_no` | `CONTENT` 0 for the chunk itself; `QUESTION` 1..n for its generated questions, numbered as `gata_chunk_questions.question_no` |
| `project_id` | Copied from the chunk, for filtering inside the index scan |
| `active` | Copied from the chunk |
| `embedding` | Untyped `vector`; the space's index casts it |

Primary key `(space_id, chunk_id, variant, variant_no)`. Deleting a question deletes its `QUESTION` vectors in every space (trigger `gata_chunk_questions_drop_vector`).

**Active rows.** A trigger `AFTER UPDATE OF active_run_id ON gata_documents` sets `active` on the chunks and embeddings of the old and new active run, in the same transaction, whether the run was completed or rolled back by hand. The HNSW indexes hold active rows only (`WHERE space_id = N AND active AND variant = ...`), so older runs stay available for rollback without slowing search.

## Search

`POST /api/v1/search` searches the active chunks of one or more projects through three retrievals, written by `ChunkSearchRepository` and fused by `SearchService` through core's `Ranking`:

| List | Source | Order |
|---|---|---|
| Content | `CONTENT` vectors, `_content_hnsw` | Cosine distance |
| Questions | `QUESTION` vectors, `_question_hnsw`, each chunk once at its closest question | Cosine distance |
| Keywords | `gata_chunks.tsv` and trigram search on `text` | BM25, mapped into [0, 1), plus 1 per code found |

The query is embedded once per query instruction among the searched projects, through the space's query spec, and that vector serves both vector lists. The content search:

```sql
WITH hits AS MATERIALIZED (
    SELECT e.chunk_id, e.embedding::halfvec(1024) <=> CAST(:query AS halfvec(1024)) AS distance
    FROM gata_chunk_embeddings e
    WHERE e.space_id = 1 AND e.active AND e.variant = 'CONTENT'
      AND e.project_id = ANY (CAST(:projects AS uuid[]))
    ORDER BY e.embedding::halfvec(1024) <=> CAST(:query AS halfvec(1024))
    LIMIT :limit
)
SELECT chunk_id, distance FROM hits ORDER BY distance, chunk_id;
```

The question search is the same scan with `variant = 'QUESTION'` and `variant_no <= :maxQuestions`. It fetches `question-overfetch` rows per chunk wanted, then keeps each chunk once at its closest question and returns that question's text; `claude/questions.md` gives its SQL.

- **Literals, not parameters.** The space id, the variant, and the dimension are written into the SQL from the space row (integers from GATA's own table), not bound. The type modifier cannot be a parameter. With a bound `space_id` or `variant`, a prepared statement's generic plan cannot prove the index's predicate, and Postgres falls back to another plan. The SQL text is built once per space and variant and cached.
- **Settings.** Each search runs in its own read-only transaction that sets `hnsw.ef_search` (`gata.search.ef-search`, raised to the rows asked for, at most 1000) and `hnsw.iterative_scan` with `set_config(..., true)`, so the settings end with it and never stay on a pooled connection.
- **Filtering.** `project_id = ANY (...)` is applied while the index is scanned. With `iterative_scan` the scan continues until enough matching rows are found, so searching a few projects out of many still returns them. `relaxed_order` is faster than `strict_order` and the outer `ORDER BY` restores the order.
- **Distance.** Cosine (`<=>`).

**Keywords.** `KeywordSearch` holds the one keyword statement, used for the live chunks and for the evaluation baselines:

- A chunk matches when it holds any word of the query, stop words left out and the rest stemmed. People type whole questions, and hardly any passage holds every word of one.
- BM25 (k1 1.2, b 0.75, length in tokens) orders the matches: a word counts more the fewer of the searched chunks hold it, and long chunks do not win by length.
- A "quoted phrase" must be in the chunk and a `-word` must not. The other words then only order the result.
- Each code of the query (`QueryCodes`: part numbers, labels, acronyms) found in `text` adds 1, so an exact part number outranks prose.
- The cost grows with the chunks that hold a word of the query: about 50 µs each, so about a second when 20,000 chunks match.

**Fusion.** The lists are fused by weighted reciprocal rank fusion (`gata.search.rrf-k`, 60):

```
score(chunk) = 1 / (k + contentRank) + w_question / (k + questionRank) + 1 / (k + keywordRank)
```

A chunk absent from a list gets nothing from it. `w_question` is `gata.search.question-weight` or the request's `questionWeight`, 0 to 1; at 0 the question search does not run. Each fused list contributes `k × gata.search.candidates` chunks.

| Mode | Lists |
|---|---|
| `VECTOR` | Content and questions fused; content distance alone at weight 0 or when no question is found |
| `KEYWORD` | Keywords |
| `HYBRID` | All three (content and keywords at weight 0) |

Each hit reports its rank in each list and, when the question list ranked it, the question that matched. Reranking and expanding hits to neighbors or whole sections by `ordinal` and `section_no` are for the retrieval application; they are made per request and need no re-ingestion.

**Evaluation.** `POST /api/v1/search/evaluate` scores a question set (questions with the pages, sections, or text that answer them) by hit rate at 1, 3, 5, 10 and k and by MRR, for every mode, question weight, and question count of its grid. `gata-in search evaluate` runs a set and saves the report with a summary table.

## Releases to GATA-CHAT

A release carries the chunks, their vectors in one space, and a manifest with the space's name, fingerprint, canonical spec, query spec, canaries, and `min_canary_cosine`. GATA-CHAT loads the vectors instead of re-embedding documents, builds every query from the manifest's query spec, refuses a release whose canaries its embedding server fails, and logs the fingerprint and query hash with each user query.

## Changing the embedding model

1. Set the new model in `deploy/.env`. On restart its fingerprint differs, so it is registered as `BUILDING` with its canaries and indexes.
2. `POST /api/embedding-spaces/{id}/backfill` embeds every active chunk and its questions into it. New runs embed into both spaces meanwhile. Activation is refused while any active chunk or question lacks its vector.
3. `POST /api/embedding-spaces/{id}/activate` makes it `ACTIVE` and the previous one `RETIRED`. Searches use it from the next query.
4. `DELETE /api/embedding-spaces/{id}` on a retired space deletes its rows, canaries, and indexes.

A rollback to a run that has no vectors in the active space is refused with a ProblemDetail naming the step 700 refresh it needs.

A model with a smaller input limit makes existing chunks too long. Activation is refused while any active chunk's `token_count`, counted by the new space's tokenizer, exceeds its budget; those documents need a refresh from step 400.

## Settings

| Where | Setting | Why there |
|---|---|---|
| Embedding space (`gata.llm.embedding.*`, then the space row) | model id and revision, dimension, pooling, normalization, templates, query instruction, input limit, tokenizer, index precision, `m`, `ef_construction`, `min-canary-cosine` | Fixed by the model; shared by every project searched together and by GATA-CHAT |
| Extraction profile `chunking` | `targetTokens` (400), `maxTokens` (800), `minTokens` (80), `overlapTokens` (0), `exclude`, `tableInlineMaxRows` (30) | Document families need different sizes: a parts manual is not a contract |
| `gata.search.*` | `ef-search` (100), `iterative-scan` (`relaxed_order`), `rrf-k` (60), `candidates` (3), `question-weight` (0.9), `question-overfetch` (5), `default-limit`, `max-limit` | Defaults for every search, tuned against the evaluation set |
| Search request | `k`, projects, mode, `questionWeight`, `maxQuestions`; in the retrieval application also neighbor expansion and reranking | Changes per query without re-ingesting |
| Code | Grouping, section boundaries, never splitting a table row, sentence splitting, header format | These keep chunks correct; as settings they would multiply what must be tested |

Overlap stays 0 by default: section boundaries keep chunks coherent, and overlap mostly duplicates hits in structured documents.

## Open points

- **Retrieval evaluation.** Chunk sizes, the header format, the query instruction, and the question weight are tuned with `POST /api/v1/search/evaluate` against a set of questions with the pages or sections that answer them. Until a set over the AWE manuals has been scored, the values above are starting values.
- **Reranking.** A cross-encoder (Qwen3-Reranker-0.6B or similar) behind an OpenAI-compatible server would rerank merged hits in the retrieval application.
- **Smaller vectors.** Qwen3-Embedding is trained with Matryoshka representation learning, so a derived space of the first 256 values, normalized again, could be made from stored vectors without calling the model, for a deployment that needs a smaller index.
- **Summaries.** Model-written chunks of their own kinds for sections and chapters are a possible addition; they could get questions through the extraction profile's `questions.kinds`.
