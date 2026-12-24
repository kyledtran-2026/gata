# Reading stored questions: plan

Step 600 stores hypothetical questions in `gata_chunk_questions`. This plan adds read access to them for building test sets: a reproducible random sample per project, and a full, paged export per document. Both can return an `EvaluationSet` that `POST /api/v1/search/evaluate` and `gata-in search evaluate` take as is. Evaluation gets a holdout so a stored question cannot find its own `QUESTION` vector.

## Decisions

| Topic | Decision | Reason |
|---|---|---|
| Scope | Active chunks only for the sample; the document's active run by default for the export, any run of the document with `runId` | The sample tests what search sees; the export also serves comparing runs |
| Randomness | Ordered by `md5(seed \|\| chunk_id \|\| question_no)`, never `random()` | The same seed returns the same sample, so a fixture can be regenerated and checked in |
| Missing seed | The server picks one and returns it | Every sample can be reproduced, including one taken without thinking about it |
| One question per chunk | `distinctChunks=true` by default | Four paraphrases of one chunk are one test counted four times |
| Paging | Keyset cursor on `(ordinal, question_no)`, pinned to the run | A STALE refresh rewrites sets in place; offsets would skip or repeat rows, a cursor names a row. Pinning the run keeps one export on one run even if another run becomes active meanwhile |
| Totals | In a separate summary call, not on each page | A count per page costs a query per page; the summary also shows what the export holds (kinds, models, prompt versions) |
| Page size | `limit` default 500, at most 2000 | A large manual is about 10k questions |
| Evaluation ids | `<chunkId>:<questionNo>` | Unique and traceable through the API. A chunk id prefix is not enough: UUIDv7 starts with a millisecond timestamp, which chunks of one run share. Ids are per run, as chunk ids are |
| Evaluation expectation | `pages` = the chunk's page labels and `documents` = its file name; when the chunk has no page labels, `sections` = its section path; with neither, `contains` = the first 80 characters of its text | Fits the current `Expect` without a format change. Pages are lenient (a neighbour on the same page counts); an exact `expect.chunks` would change `evaluation.ndjson` in the release format and is left out |
| Evaluation group | The chunk's kind | The existing per-group report then splits the scores by kind |
| Holdout | `excludeOwnQuestion` on `EvaluationSet`, default false; the question list ignores stored questions whose `question_sha256` equals the SHA-256 of the evaluation question's text | A stored question otherwise finds its own vector at distance about 0 and its chunk ranks 1 through the question list whatever retrieval is worth |
| Holdout placement | Applied after the HNSW scan, in the reduction to one row per chunk | `gata_chunk_embeddings` has no `question_sha256`; joining it inside the scan would break the index plan. Dropping a few of the overfetched rows changes nothing that matters |
| Table access | `JdbcClient` | Worker and ingestion tables, by the project's convention |

## API

```
GET /api/v1/projects/{projectId}/questions/sample
    ?n=50&seed=42&kinds=TEXT,TABLE&maxQuestionNo=3&distinctChunks=true&documentIds=...&format=json|evaluation
GET /api/v1/documents/{documentId}/questions/summary?runId=
GET /api/v1/documents/{documentId}/questions?limit=500&after=<cursor>&runId=&format=json|evaluation
```

| Parameter | Rule |
|---|---|
| `n` | 1 to 1000, default 50 |
| `seed` | Any long; absent means the server picks one |
| `kinds` | `ChunkKind` names; absent means all |
| `maxQuestionNo` | 1 to 20, default 20; the same meaning as `maxQuestions` in search and the release rule |
| `documentIds` | Optional; each must belong to the project, else 400 |
| `after` | Opaque cursor from `next`; a cursor of another run or document is 400 |
| `runId` | Must be a run of the document, else 400; absent means the active run; no active run is 404 |

Access: `@Access(PROJECT, READ)` on the sample, `@Access(DOCUMENT, READ)` on the document calls.

Responses:

```java
public record StoredQuestion(UUID chunkId, UUID documentId, String fileName, int ordinal, ChunkKind kind,
                             @Nullable String sectionPath, List<String> pageLabels,
                             int questionNo, String question, String model, String promptVersion) {
}

public record QuestionSample(UUID projectId, long seed, int n, int returned, List<StoredQuestion> questions) {
}

public record QuestionPage(UUID documentId, UUID runId, List<StoredQuestion> questions, @Nullable String next) {
}

public record QuestionSummary(UUID documentId, UUID runId, boolean activeRun, int chunks, int chunksWithQuestions,
                              int questions, int failedSets, Map<ChunkKind, KindCount> byKind,
                              Map<Integer, Integer> byQuestionNo, List<ModelCount> models) {
    public record KindCount(int chunks, int questions) { }
    public record ModelCount(String model, String promptVersion, int sets) { }
}
```

`format=evaluation` answers `application/yaml`: a comment line naming the project or document, run, seed, and filters, then an `EvaluationSet` with `projects` set and the questions. Paged evaluation output is one page of questions; the CLI joins the pages.

Example (customer Peterbilt Trucks):

```yaml
# sample of Peterbilt Trucks/Service Manuals, seed 42, n 50, kinds TEXT,TABLE, maxQuestionNo 3
projects: [0195f0c2-7a1e-7c3d-9b2a-5e8f1d2c4a6b]
questions:
  - id: 0195f3a1-2b4c-7d8e-9f01-23456789abcd:2
    group: TABLE
    question: What torque is applied to the drain plug on the Peterbilt 579 rear axle?
    expect:
      pages: ["6-11"]
      documents: [Peterbilt-579-Service.pdf]
```

## Stage 1: repository and records

- Package `net.peaxy.gata.intake.questions.read`: `StoredQuestion`, `QuestionSample`, `QuestionPage`, `QuestionSummary`, `StoredQuestionRepository`.
- Sample SQL:

```sql
WITH picked AS (
    SELECT q.chunk_id, q.question_no, q.question,
           row_number() OVER (PARTITION BY q.chunk_id
                              ORDER BY md5(:seed || q.chunk_id::text || q.question_no)) AS rn
    FROM gata_chunk_questions q
    JOIN gata_chunks c ON c.id = q.chunk_id
    WHERE c.project_id = :projectId AND c.active
      AND q.question_no <= :maxQuestionNo
      AND (CAST(:kinds AS varchar[]) IS NULL OR c.kind = ANY (CAST(:kinds AS varchar[])))
      AND (CAST(:documents AS uuid[]) IS NULL OR c.document_id = ANY (CAST(:documents AS uuid[])))
)
SELECT p.chunk_id, p.question_no, p.question, c.document_id, d.file_name, c.ordinal, c.kind,
       c.section_path, c.page_labels, s.model, s.prompt_version
FROM picked p
JOIN gata_chunks c ON c.id = p.chunk_id
JOIN gata_documents d ON d.id = c.document_id
JOIN gata_chunk_question_sets s ON s.chunk_id = p.chunk_id
WHERE (NOT :distinctChunks OR p.rn = 1)
ORDER BY md5(:seed || p.chunk_id::text || p.question_no)
LIMIT :n;
```

- Page SQL: the same columns for `c.ingestion_run_id = :runId AND (c.ordinal, q.question_no) > (:afterOrdinal, :afterQuestionNo)`, `ORDER BY c.ordinal, q.question_no`, `LIMIT :limit + 1`; the extra row only says there is a next page.
- Summary SQL: counts over the run's chunks, sets, and questions, grouped by kind, by `question_no`, and by model and prompt version; `failedSets` counts FAILED sets.
- Column names are checked against `V1_08__chunks.sql` and the documents migration while writing the SQL (`file_name` in particular).
- Tests against Postgres, with a small fixture of two documents, both kinds, and a FAILED set: the same seed returns the same rows in the same order; another seed returns another order; `distinctChunks` gives one row per chunk; `maxQuestionNo`, `kinds`, and `documentIds` filter; inactive chunks never appear; paging through a document returns every question exactly once in document order; a FAILED set contributes no questions and is counted in the summary.
- Done when the tests pass and each query's plan on the development database reads the run or project through an index.

## Stage 2: service, cursor, controller

- `QuestionCursor`: `v1:<runId>:<ordinal>:<questionNo>`, base64url without padding. `encode` and `decode`; `decode` rejects anything else as `Invalid`.
- `QuestionReadException`, sealed: `NotFound` (project, document, run, or no active run) and `Invalid` (parameters, cursor, run of another document). One `@ExceptionHandler` maps them to `ProblemDetail` with an exhaustive switch.
- `StoredQuestionService`: validation by the table above, seed chosen with `RandomGenerator.getDefault().nextLong()` when absent, run resolution, cursor checks, paging.
- `StoredQuestionController` with the three GETs; `format` absent or `json` answers JSON.
- Tests: `QuestionCursorTest` (round trip, tampered and foreign cursors); service tests for each 400 and 404; the new endpoints added to `AccessMatrixTest` (READ passes, another customer's project and document are refused).
- Done when the endpoints answer on the development server for a real project.

## Stage 3: evaluation output

- `EvaluationExport`, a pure function from questions and context to `EvaluationSet` and its comment line, with the id, expectation, and group rules above.
- `format=evaluation` on the sample and the page, answered as YAML with the mapper that reads `EvaluationSet` bodies.
- Tests: `EvaluationExportTest` for each expectation fallback (pages, then section, then contains), ids unique within a set, group equal to kind; a round trip: the YAML written parses back to the same `EvaluationSet` and passes `EvaluationService.validate`.
- Done when a sample written by the endpoint is posted unchanged to `/search/evaluate` and scored.

## Stage 4: holdout in evaluation

- `EvaluationSet.excludeOwnQuestion` (`@Nullable Boolean`, false when absent); echoed in the report.
- `ChunkSearchRepository.questions` takes `@Nullable String excludeSha256`. The reduction step joins the hit's question and drops it when the hashes are equal:

```sql
), best AS (
    SELECT DISTINCT ON (h.chunk_id) h.chunk_id, h.variant_no, h.distance
    FROM hits h
    JOIN gata_chunk_questions q ON q.chunk_id = h.chunk_id AND q.question_no = h.variant_no
    WHERE CAST(:exclude AS char(64)) IS NULL OR q.question_sha256 <> CAST(:exclude AS char(64))
    ORDER BY h.chunk_id, h.distance, h.variant_no
)
```

  The final join to `gata_chunk_questions` then reads the question from `best`'s join. The scan in `hits` is unchanged, so its index plan is unchanged.
- `EvaluationService` computes the SHA-256 hex of each question's UTF-8 text, the same as the column's check constraint, and passes it when the holdout is on. `POST /api/v1/search` is unchanged.
- Tests: a stored question evaluated with the holdout off ranks its chunk 1 through the question list; with it on, the question list does not return that chunk through that question (it may still through another of its questions, which is a fair match); a question whose text matches nothing stored is unaffected.
- Done when an evaluation of a 50-question sample on a real project shows the question-list scores with and without the holdout, and the content and keyword lists score the same in both.

## Stage 5: CLI

In `scripts/gata-in`:

- `questions sample --project ID|Customer/Project [--n 50] [--seed] [--kinds TEXT,TABLE] [--max-question-no] [--all-per-chunk] [--document ID…] [--format evaluation|json] [--out FILE]`. The default output name carries the project and seed (`sample-<project>-s<seed>.yaml`), so the file says how to make it again.
- `questions export --document ID [--run ID] [--format evaluation|json] [--limit 500] [--out FILE]`: prints the summary, then pages until `next` is null, and writes one file (one `EvaluationSet`, or a JSON array).
- `search evaluate` needs no change: `excludeOwnQuestion: true` goes in the set file.
- Tests against the fake server: sample query parameters and output name; export joining three pages, stopping at `next: null`, and reporting a 400 on a stale cursor.
- Done when `gata-in questions sample … | gata-in search evaluate --set …` works end to end on Windows.

## Stage 6: documentation

- `claude/questions.md`: a section "Reading stored questions" with the three endpoints, the parameters, the evaluation output, and the holdout, and why scores from generated questions are an upper bound (they reuse the chunk's own wording) next to hand-written sets and, later, GATA-CHAT feedback.
- `claude/gata-in-plan.md` command table: `questions sample` and `questions export`.
- `EvaluationSet` Javadoc: `excludeOwnQuestion`.

## Open points

- **Exact expectation.** `expect.chunks` (chunk ids, or document plus ordinal) would score a generated question against its own chunk only. Worth adding if page-level matching proves too lenient; it changes `evaluation.ndjson` in the release format.
- **Sample size.** The sample sorts every question of the project. If a project grows past a few hundred thousand questions, `TABLESAMPLE` on chunks with a repeatable seed is the next step.
