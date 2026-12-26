# Search quality plan

Follows `claude/retrieval-fixes-plan.md`. Search learns which equipment each document covers and uses it to look in the right manuals first, a reranker orders the candidates, and the evaluation says why a question missed, so each change is kept or dropped on evidence.

## 1. Evidence

68 technician questions on the Peterbilt project after the keyword fix, before the refresh (`claude/baseline-results.md`):

| Setting | Hit@1 | Hit@5 | Hit@10 |
|---|---|---|---|
| `SIMPLE HYBRID` | 14 | 39 | 43 |
| `HYBRID w0` | 21 | 38 | 42 |
| `HYBRID w0.9 q10` | 17 | 39 | 46 |

| Finding | Answer |
|---|---|
| 46 questions name a truck. In the first run the right manual was in the top 3 for 34 of 68 on L4 and 45 on L0 | Facets (stages 2 and 3) |
| 7 questions have their page at ranks 6 to 10; 22 have none in the top 10 | Reranker (stage 4) for those whose page is among the candidates |
| Predicted questions gain 4 at hit@10 and lose 4 at hit@1 | Weight tuning (stage 5) |
| Whether the 22 fail on the manual, the passage or the order is not known | Miss reasons (stage 1) |

## 2. Order

| Stage | Content | Migration | Model time | Depends on |
|---|---|---|---|---|
| 0 | The one refresh of `retrieval-fixes-plan.md`, the baselines and the scoring after it | no | hours | |
| 1 | Evaluation: why a question missed (built; build and tests on Windows pending) | no | none | nothing |
| 2 | Document facets: table, step 650, review API (built; build and tests on Windows pending) | `V1_31` | 1 call per document | nothing |
| 3 | Facets in search (matcher built; retrieval, fusion and evaluation open) | no | none | 1, 2 |
| 4 | Reranker (client, ordering, settings and startup check built; search and evaluation open) | no | at query time | 1; the facets of 2 improve its input |
| 5 | Weights, duplicates, glossary | no | none | 3, 4 |
| 6 | Context lines, as a trial | no | 1 call per TEXT chunk of 3 manuals | 5 |
| 7 | Release format and documentation | no | none | 3 to 6 |
| 8 | Unseen questions | no | none | all |

Stages 1 and 2 are deployed when the refresh of stage 0 has finished, so a restart does not interrupt it, and stage 1 before the scoring, so that scoring already has the reasons. The scoring after the refresh is the reference for every later comparison.

Stage 3 of `retrieval-fixes-plan.md` (index and back-cover text) is left out: since the keyword fix the back cover is the first hit for no question and an index page for one.

**Rule for keeping a change.** Compare with the stage before on the 68 questions: keep it when it gains more questions than it loses at hit@5 and does not lower hit@10. Gained and lost questions are listed each time. 68 questions show large effects only, and they were read while fixing, so no result on them is quoted outside the team.

Hit@10 and hit@20 count beside hit@5, because GATA-CHAT is expected to use a model with a larger context window that can read more passages.

## 3. Stage 1: why a question missed

`EvaluationService` adds a `MissReason` per question and setting, and its counts per setting and group (`misses`).

| Value | Meaning | What fixes it |
|---|---|---|
| `NONE` | Right page in the top 5 | |
| `RANKING` | Right page among the candidates, below the top 5 | Reranker, weights |
| `PASSAGE` | An expected document is among the first 10 results, its right page is not among the candidates | Chunking, context lines, glossary |
| `DOCUMENT` | No expected document in the first 10 results | Facets |

- Values are tested in this order, `NONE`, `RANKING`, `PASSAGE`, `DOCUMENT`, so each question has exactly one.
- Candidates are every chunk of the lists the setting fuses, before the cut to k.
- The cutoffs 5 and 10 are fixed, whatever k a set asks for, so reports count alike.
- Per question and setting also `candidateRank`, the rank of the first answering chunk among all candidates, and `documentRank`, that of the first chunk of an expected document. `candidateRank` says how deep a reranker must read to reach the answer.
- Per setting: `documentInTop3` of `documentQuestions`, the questions with an expected document in the top 3 of those that name one.
- A question without `documents` in its expectation is `RANKING` when its page is a candidate below the top 5, else `PASSAGE`, and is left out of `documentQuestions`.
- Graded as `firstRelevant`, by the whole expectation, for baselines too.
- Catalogued as `missReason`, API only.

| File | Content |
|---|---|
| `MissReason` (`net.peaxy.gata.intake.search`) | The values, and `of(candidateRank, documentRank)`, which picks one |
| `EvaluationService` | Changed in place: ranks each setting's whole candidate list once; its first k are the results as before |
| `MissReasonTest`, `EvaluationMissesTest` | Each value and cutoff, counting per setting and group; answers beyond k, through the real `SearchService` |
| `claude/scripts/miss-reasons.ps1` | Reads a saved report: the counts, how many `RANKING` misses a reranker of 50 could reach, the missed questions. With `-Before`, the questions gained and lost against an earlier report and the rule of section 2 |

- No migration, no refresh, no rebuild of the baselines. The report only gains fields.
- Checked here: compiled on Java 21 with stand-ins; both tests and `EvaluationBaselinesTest` pass against them; the script run on PowerShell 7.4 with made-up reports. Not run here: Maven, Spring, Java 25, the enum catalog's startup check, Windows PowerShell 5.1.
- **Done when** `mvn test -pl gata-intake -am` passes and the 68 questions are scored after the refresh with a reason for each miss. The counts decide whether stage 3 or stage 4 is built first.

## 4. Stage 2: document facets

A facet is one fact about what a whole document covers: "Model 520", "PACCAR PX-9". The chat model proposes facets, code checks their evidence, search uses them at once, and a person corrects them when needed.

### Schema (`V1_31__document_facets.sql`)

| Table | Content |
|---|---|
| `gata_document_facets` | One fact per row: `facet`, `value`, `value_key`, `aliases`, `status`, `source`, `evidence`. Unique per document, facet and `value_key`. `evidence` is NULL exactly for a reviewer's value |
| `gata_document_facet_sets` | One row per document asked: `status`, `input_sha256`, `model`, `prompt_version`, `proposed`, `refused`, `duration_ms`, `error`. A document with no facets is not asked again either |

- Rows belong to the document, not to a run, so a correction outlives a re-ingestion.
- A model is stored without the word "model" and without its make, which has a row of its own: "Peterbilt Model 330" and "330" are one facet.
- `value_key`: lower case, letters and digits only, no space between a letter and a digit. "PX-9" and "PX 9" are one facet, so a rejected value is not proposed again under another spelling.
- The migration adds step 650 to whatever step list a type with a parsing step has, and to its optional steps. It can run twice.
- Enums: `facetKind` and `facetStatus` in `gata-core`, because stage 3's matcher is there; `facetSource` in `gata-intake`; `generationStatus` claims the set's `status`.

### Status

| Status | Used by search | Changed by a rerun |
|---|---|---|
| `PROPOSED` | yes | replaced |
| `CONFIRMED` | yes, with the same weight | no |
| `REJECTED` | no | no |

### Step `document_facets` (650)

- Phase POST_CHUNKING, service CHAT, optional, for every type with a parsing step; not for uploaded images. The migration adds the catalog row and the step lists; `Step` and `gata.worker.lanes.llm.steps` gain 650.
- **After chunking on purpose.** The step needs no chunks, but a refresh from step 400 or earlier writes new chunks and loses their predicted questions. From 650, a refresh runs 650, 700 and 1000 and keeps chunks, questions and vectors:

  ```
  POST /api/v1/projects/{projectId}/refresh?fromStep=document_facets&mode=STALE
  ```

- **Input,** at most 8,000 characters: file name; title line and printed id; text of the first 5 pages; headings of chapters; and the model mentions, up to 20 short passages of the whole document that hold "Model" or a name from the customer, project, title or file name before a number, the most frequent first, with count and page. The mentions are for manuals whose first pages name no model. Only printed text is used (`TEXT` and `TABLE_ROWS` chunks), never a figure or table description, which another model wrote.
- Settings `gata.facets.*`: `enabled` (`FACETS_ENABLED`, true), `max-tokens` (`LLM_FACETS_MAX_TOKENS`, 4096), `max-input-chars` (8000), `opening-pages` (5).
- **Prompt:** list what the document **covers**, not what it mentions; quote the evidence word for word; name components as products ("PACCAR PX-9"), never as a class ("engine"); return nothing when the text does not say.
- **Skip:** a `DONE` set with the same input hash, model and prompt version is kept, so an unchanged document makes no call.
- **Errors:** as for the other optional model steps (`claude/step-outcomes.md`). The recorded item is the document, so `failureItemType` gains `DOCUMENT` in the enum and its `CHECK`.

### Evidence check (`FacetEvidence`, pure)

A proposed row is stored only when:

1. its evidence is in the document's words that were sent, compared in lower case with spaces collapsed. GATA's own labels and counts ("14 times") are never evidence;
2. every number of the value is in the evidence with no digit beside it: "348" is not found in "3480", but "535" is in "MODEL535", which is how `md_opman_y53-6113-1a1_print_1.pdf` prints its title ("MODEL535 ODEL536 MODEL537 ODEL548");
3. letters printed as one code with a number (PX-9, T680) are in the evidence with it; the other words of such a value are somewhere in the text sent, so "PACCAR" may come from the cover;
4. a value without a number has all its words in the evidence;
5. a year is four digits.

The check cannot tell whether a document covers the equipment or only mentions it. That is the model's judgment, and a reviewer's.

A list written as one value ("325, 330 and 337") becomes one row per model. Aliases are built by code from the value ("PACCAR PX-9" gives "PX-9", "PX9" and "PX 9"). Refused rows go to `refused` with the reason.

### API

```
GET    /api/v1/projects/{projectId}/facets?status=&facet=     READ   documents with their facets and evidence
GET    /api/v1/documents/{documentId}/facets                  READ
POST   /api/v1/documents/{documentId}/facets                  WRITE  add one: REVIEWER, CONFIRMED
PUT    /api/v1/documents/{documentId}/facets/{id}             WRITE  status, value or aliases
```

There is no DELETE: a deleted proposal would come back at the next run, a rejected one does not. For a wrong model, reject its row and add the right one; a new value on the row is for another spelling, and confirms it. 409 when the document has the value already. Rows in `claude/key-management-plan.md`.

- Tests: `FacetEvidenceTest`, `FacetTextTest`, `FacetInputTest`, `DocumentFacetStepHandlerTest`, `DocumentFacetAccessTest`; `StepTest` and `ModelServiceTest` know the step. `StepOutcomesIntegrationTest` needs `registry.add("gata.facets.enabled", () -> "false")`, because its stub chat model cuts off and delays every request that holds its markers, and the facet call sends the document's opening text.
- Checked here: compiled on Java 21 with stand-ins; the four unit tests pass; `V1_31` run twice on Postgres 16 after the earlier migrations except `V1_29` and `V1_30`, with stand-ins for `uuidv7()` and pgvector; the step, its storage and the review service run against that schema with made-up model answers. Not run here: Maven, Spring, Java 25, the access test, `StepTest`, the enum catalog's startup check, Postgres 18, the real chat model.
- **Done when** the 15 Peterbilt documents have sets, no row with an invented number, and a person has compared the rows with the manuals and noted how many were right, wrong and missing. `1637661964_medium_duty_operators_manual.pdf` is checked for 325, 330, 337 and 348, which its file name does not give. The comparison is made before any row is confirmed, so stage 3 can be scored on proposals alone.

## 5. Stage 3: facets in search

### Matching (`FacetMatcher` in `gata-core`, pure, no model call)

```java
/** What a document covers, as search needs it. */
public record DocumentFacet(UUID documentId, FacetKind kind, String value, List<String> aliases) {
}

/** The documents a query points to, and why; no documents when it names no equipment. */
public record FacetScope(Set<UUID> documents, List<Match> matches) {
    public record Match(FacetKind kind, String value, String matchedText, Set<UUID> documents) {
    }
}

FacetScope scope = FacetMatcher.match(query, facets, searchedDocuments);
```

- In `net.peaxy.gata.core.facet`. The caller passes `PROPOSED` and `CONFIRMED` facets of the searched documents.
- Text is compared as letter runs and digit runs: "PX-9", "PX 9" and "px9" are one. A number must stand alone: 520 is not in "1520", "T520", "520A" or "3432-520".
- Up to 2 other words may stand between the words of a name: "PACCAR Steer Axle" is found in "PACCAR 20k steer axle".

- `MODEL` and `COMPONENT` select documents; several matches select the union, because "PX-7 in my 579" concerns both manuals.
- `YEAR` only narrows: documents of another year leave, documents without a year stay. It is ignored when no selected document is of that year.
- `MAKE` selects nothing alone, since most documents of a project share it. `DOC_TYPE` is shown and not used for matching.
- **Weak values.** Digits alone ("520") or one ordinary word ("conventional") count only when the query also has that document's make, or the word "model" before them. For digits, "my 579" is enough, and so is a list whose first number counts ("my 567 or 579"). Digits before a unit ("520 lb-ft") or after a word such as "page" or "part number" never count.
- A scope of more than half the searched documents is dropped, because it separates nothing; its matches are still reported.
- A missed match leaves the search as it is without facets, so the rules prefer missing one to inventing one. Informal names ("20k front axle" for the steer axle) match when a reviewer adds them as an alias.
- Checked here: compiled on Java 21; the 11 tests of `FacetMatcherTest` pass; 300,000 random queries without an error. Not run here: Maven, Java 25, facets of the real manuals.
- It is in `gata-core` because GATA-CHAT must select the same documents for the release's scores to hold.

### Retrieval and fusion

- The unrestricted lists run as before. With a scope, content, question and keyword retrieval also run within its documents.
- All lists are fused, the restricted ones with `gata.search.facet-weight` (1.0; 0 turns facets off).

```
score(chunk) = Σ over lists: w_list / (k + rank)
restricted lists: facet-weight × the weight of the same unrestricted list
```

| Alternative | Why not |
|---|---|
| Keep only the scope's documents | A question about a 579 may be answered in the PX-9 or axle manual, and a wrong facet would hide the right one |
| Raise the score of the scope's chunks | A chunk that is not a candidate cannot be raised |

- `Rrf` gets a general `fuse(List<RankList>, k, limit)`; the three-list form calls it, so results without a scope stay identical.
- The restricted vector scan is exact: a few manuals hold thousands of vectors, and an HNSW scan with so selective a filter would walk most of the index. The distance is computed in a `MATERIALIZED` CTE, so the planner does not use the index:

```sql
WITH scoped AS MATERIALIZED (
    SELECT e.chunk_id, e.embedding::halfvec(1024) <=> CAST(:query AS halfvec(1024)) AS distance
    FROM gata_chunks c
    JOIN gata_chunk_embeddings e ON e.chunk_id = c.id AND e.space_id = 1 AND e.variant = 'CONTENT'
    WHERE c.active AND c.document_id = ANY (CAST(:documents AS uuid[]))
)
SELECT chunk_id, distance FROM scoped ORDER BY distance, chunk_id LIMIT :limit;
```

- The result names the matches with their status, and each hit its restricted ranks, so a wrong facet is seen where it does harm.
- Baselines have no facets: a simple pipeline does not know what a manual covers.

### Evaluation

- `facetWeights` joins the grid (`[0, 0.5, 1]`); settings read `HYBRID w0.9 q10 f1`.
- Scored twice: with proposals as the model wrote them, then after review. The first is GATA without setup work, the second shows what review adds.
- Tests: matching (weak aliases, units, union, year, dropped scope); a query without equipment gives exactly the result it gave before; a wrong facet leaves the right chunk in the results; the restricted SQL against the stack.
- **Done when** `DOCUMENT` misses fall on the 68 questions, the rule of section 2 holds, and the added time per search is recorded.

## 6. Stage 4: reranker

A cross-encoder reads the query and a passage together and scores how well the passage answers it. It reorders the first fused candidates, 50 unless the scoring shows that fewer do as well.

- **Model:** Qwen3-Reranker-0.6B on vLLM, on the machine that runs MinerU (`vllm-reranker-gata` in `compose.yaml`). Apache 2.0, so it can ship in a commercial product. The 4B model is the second candidate if 0.6B gains too little and the GPU has room.
- **Probe:** the original checkpoint needs its overrides and its prompt template on vLLM; without them it answers with meaningless scores instead of an error. Startup, and every return after an outage, scores a passage that answers a fixed question and one that does not. Searches use the server only when the two are clearly apart.
- **Measured** with random passages of about 440 tokens on the RTX 3090 Ti that also runs MinerU, called over the network from the development machine, 20 requests each, MinerU idle:

  | Passages | Median | p95 |
  |---|---|---|
  | 20 | 489 ms | 501 ms |
  | 30 | 588 ms | 611 ms |
  | 50 | 804 ms | 843 ms |

  About 10 ms per passage and 280 ms that do not depend on their number. A right passage scored 1.000 and a wrong one 0.000. The L4 with the chat and embedding models has 2.4 GB free, too little for a third model.
- **Input per passage:** the document's facets, then header and text. "Covers: Peterbilt 325, 330, 337, 348" tells the reranker what the header may not, without changing a stored vector.

| In `gata-core`, `net.peaxy.gata.core.rerank` | Content |
|---|---|
| `Reranker` | `List<Double> score(String query, List<String> passages)`: one score per passage, in the order given |
| `VllmReranker` | vLLM's `POST /v1/rerank`. An answer without a score for every passage is refused |
| `RerankPassage` | The text a chunk is reranked as; at most 6,000 characters |
| `Reranking` | Orders candidates by their scores, to any depth |
| `RerankProbe` | The check above |

| In GATA-IN, `net.peaxy.gata.intake.rerank` | Content |
|---|---|
| `RerankProperties` | `gata.llm.rerank.*`: `enabled` (`RERANK_ENABLED`, false), `url` (`RERANK_URL`, ending in /v1), `model` (`RERANK_MODEL`), `candidates` (`RERANK_CANDIDATES`, 50), `request-timeout` (`RERANK_TIMEOUT`, 2s), `evaluation-timeout` (30s), `retry-interval` (30s) |
| `RerankService` | `scoreForSearch` gives nothing when the server fails, and `scoreForEvaluation` throws |
| `RerankStartupCheck` | The probe, under `gata.llm.startup-check.mode`: with FAIL, an enabled reranker that cannot be used stops startup |
| `RerankTestController` | `POST /api/v1/llm-test/rerank`: scores and time from where GATA runs |

- **Order:** by reranker score; equal scores keep the fused order. Candidates beyond the depth follow.
- **Failure:** a search whose reranker does not answer returns the fused order with `reranked: false`, and searches leave the server alone for the retry interval. An evaluation stops instead, so a report never mixes both.
- `rerankDepths: [0, 20, 30, 50]` joins the evaluation grid, 0 being off; settings end in `rr20`. A passage's score does not depend on the others, so each candidate list is scored once, at the largest depth.
- The report records the model, the probe's two scores, and the median and 95th percentile of the reranker's time.
- Checked here: compiled on Java 21 with stand-ins; `VllmRerankerTest`, `RerankPassageTest`, `RerankingTest` and `RerankServiceTest` pass. Not run here: Maven, Spring, Java 25, the classes against the real server.
- **Done when** `RANKING` misses fall, the rule of section 2 holds, and the 95th percentile is within the limit of section 10. Otherwise it stays off by default, and the result is recorded.

## 7. Stage 5: weights, duplicates, glossary

- **Weights.** One grid on the refreshed documents: `questionWeights: [0, 0.5, 0.8, 0.9]`, `facetWeights: [0.5, 1]`, with and without the reranker. A default changes only when the better value also wins on its neighbours in the grid, not for one lucky point.
- **Duplicates.** Results whose text is the same after collapsing spaces are shown once, before the cut to k. The copy from the facet scope stays, else the best ranked; the hit lists the other documents. `paccar_steer_axle_operators_manual_2018.pdf` is in the project twice, and manuals share passages.
- **Glossary.** Stage 2 of `claude/acronym-glossary-plan.md`: a query's "DPF" also matches "Diesel Particulate Filter" and the reverse. With any-word matching, the long form must match as a phrase, or its single words would bring in every chunk with "filter".
- **Done when** each has its own scoring and the rule of section 2 decided it.

## 8. Stage 6: context lines, as a trial

Step 500 is built and off. Its aim, saying what a chunk is about, is partly met by the document line and the facets, so it runs only when `PASSAGE` misses remain.

- Three manuals with the most `PASSAGE` misses. `gata.context.enabled` covers the deployment, so the trial refreshes only those runs from step 500, with no other run in work, and the setting goes back to off before anything else runs.
- Chunks and predicted questions are kept; only content vectors change.
- **Done when** the questions about those manuals are scored before and after, with the chat-model time per manual. Turning it on for all is a decision with both numbers.

## 9. Stages 7 and 8

**Stage 7: release and documentation.**

- `data/facets.ndjson` (`documentId`, `facet`, `value`, `aliases`, `status`; no rejected rows), and `data/references.ndjson` from `gata_chunk_references`, so GATA-CHAT can follow "see Table 7-8". The glossary goes with stage 3 of its own plan. All are new optional entries, so the format takes a minor version.
- The manifest's evaluation settings carry the facet weight, the reranker's model and the depth.
- `claude/chunking.md` (*Search*), a new `claude/document-facets.md`, `claude/enums.md`, `claude/step-outcomes.md`, `claude/dev-runbook.md`, `claude/ui-api-notes.md` (the review list), `claude/key-management-plan.md`.

**Stage 8: unseen questions.** The set of about 60 from `retrieval-fixes-plan.md`, stage 5, not read by anyone changing GATA. It also needs:

- questions that name no equipment;
- questions that name a truck but are answered in a component manual;
- questions about tables, in the share technicians really ask them.

Settings are fixed before scoring, it is scored once, and the result is reported whatever it is.

## 10. Decisions

| Topic | Decision | Reason |
|---|---|---|
| Unreviewed facets | Search uses `PROPOSED` rows | A new manual gains at once, and review corrects instead of blocking |
| Facets in embedded text | No | A corrected facet would mean new vectors and new predicted questions |
| Reading the query | Aliases in code, no model | No added model call at query time |
| `gata_documents.subject` | Stays optional and is not needed for this plan | It changes the header, so it needs step 400 again; facets do not |
| Other metadata (dates, ids, revisions, kinds) | Not embedded | It does not say what a passage is about and blurs its vector |

**Open, for Kyle:**

1. **Reranker time.** Proposed limit: 500 ms at the 95th percentile for 50 candidates on the ML box.
2. **Who writes the unseen questions,** and by when. It takes the longest outside the code, so it should start first.

## 11. Not in this plan

- **A larger embedding model.** It means embedding everything again. Considered when `PASSAGE` misses remain after stage 6; the embedding spaces already allow two models side by side.
- **Section summaries, more questions per chunk, model-written keywords.** The measurements do not show a gain from more generated text.
- **Asking the user which truck** when the query names none and the results come from several: GATA-CHAT's part, with the facets as the choices.
