# Hypothetical questions (HyPE)

How GATA generates the questions a technician would ask of each chunk (step 600, `questions`), embeds them next to the chunk (step 700), and uses them in search. Package `net.peaxy.gata.intake.questions`; search in `net.peaxy.gata.intake.search`, with fusion in `net.peaxy.gata.core.search`.

A user's question and a passage from a manual are written differently, and embedding models cluster text by form as well as meaning. A question therefore lands closer to other questions than to the passage that answers it. Step 600 has the chat model write questions that each chunk answers. Step 700 embeds them as `QUESTION` variants of the chunk, so a query is also matched question to question. All the work happens at intake: GATA-CHAT still embeds one query and makes no LLM call.

Background: HyPE (Vake, Vičič, Tošić, IEEE Access 2025) indexes only generated questions; QuOTE (arXiv 2502.10976) stores them next to their chunks, deduplicates hits by chunk, and found about 10–15 questions per chunk to work best. Gains are largest for questions about one fact or procedure, small where queries share many words with the text, and mixed for multi-hop questions. GATA keeps the content vectors and fuses the two retrievals with a weight, so the evaluation set decides how much questions count.

## Settings

| Where | Setting | Meaning |
|---|---|---|
| Question settings (family, project, default; see *Counts*) | `perChunk` (10) | Questions for a chunk of a selected kind without a count of its own, most likely first. 0 turns the step off. At most 20 |
| | `perKind` (`FIGURE` 5, `TABLE_DESCRIPTION` 4) | Counts for single kinds, overriding `perChunk`; 0 gives a kind none. At most 20 each |
| | `kinds` (`TEXT`, `FIGURE`, `TABLE_DESCRIPTION`) | Chunk kinds that get questions |
| | `minTokens` (40) | Chunks whose text (header excluded) is shorter get none |
| Project | `question-profile` | The question profile version the project's questions are written with; see *Question profiles* |
| `gata.questions.*` | `default-profile` (`technician`) | Built-in question profile of a project that selects none |
| | `max-tokens` (4096) | Output limit of one call, reasoning included; the answer itself is at most about 1,500 tokens |
| | `max-concurrent-calls` (`${CHAT_CONCURRENCY:1}`) | Chat calls at once for questions, across all runs |
| `gata.search.*` | `question-weight` (0.9) | Weight of the question list in fusion. 0: question vectors are not searched |
| | `question-overfetch` (5) | Question rows fetched per candidate chunk before grouping by chunk |
| Search request | `questionWeight` | Overrides `question-weight` for one request |
| | `maxQuestions` | Only questions with `question_no ≤ N` are searched, 1 to 20 (default all); shows what a release with N questions per chunk finds |
| Release export | `maxQuestionsPerChunk` | Questions per chunk the release carries (`question_no ≤ N`) |

**Why the count is split.** Intake runs once; its releases may go to a tablet and to a cloud deployment. Step 600 generates the larger number and each release carries the first N: 5 for a tablet, where the index must stay small, 10 elsewhere. The prompt asks for the most likely questions first, so the first 5 are the best 5. Raising a count later regenerates the sets it applies to; lowering it trims them.

### Counts

**Per kind.** A passage of procedure text answers many distinct questions. A figure's description answers fewer (what a callout is, where a part sits, what a label reads), and a table description mostly "which table lists X", since the values are in row chunks that keyword search finds. Asking every kind for the same count pads the thinner ones with near-duplicates, which crowd the question index, and spends chat time for nothing. So each kind has its own count: `perKind`, falling back to `perChunk`. The defaults give text 10, figures 5, and table descriptions 4, so a release carrying 5 questions per chunk loses nothing on figures or tables.

**Three layers.** Each value comes from the first layer that sets it:

1. **Document family**: the `questions` section of the extraction profile the run recorded. A family sets only what really differs for its documents, for example a parts catalog with `perKind: {TABLE_DESCRIPTION: 2}`.
2. **Project**: `gata_project_question_settings`, through `PUT /api/v1/projects/{projectId}/question-settings`.
3. **Defaults**: `QuestionSettings.DEFAULT`.

Values are resolved one by one (`QuestionSettings.resolve`), and per-kind counts kind by kind, so a family that sets only its table-description count keeps the project's figure count. `kinds` comes whole from one layer. `perChunk: 0` in any layer that wins turns questions off, whatever `perKind` says; an empty `kinds` list is refused, because it would turn them off without saying so.

Built-in profiles (`generic`, `mil-std`) have no `questions` section, so each project's settings decide for them. A family's settings apply in every project of the customer that uses the profile, and a project cannot override them: a project that needs other counts for those documents uses a profile that leaves them unset.

```yaml
# In an extraction profile; every key is optional.
questions:
  perChunk: 8
  perKind: {FIGURE: 3, TABLE_DESCRIPTION: 2}
  kinds: [TEXT, FIGURE, TABLE_DESCRIPTION]
  minTokens: 40
```

```
GET    /api/v1/projects/{projectId}/question-settings   the project's settings, the defaults, and what a family that sets nothing gets
PUT    /api/v1/projects/{projectId}/question-settings   {"perChunk": 8, "perKind": {"FIGURE": 3}, "kinds": null, "minTokens": null}
DELETE /api/v1/projects/{projectId}/question-settings   back to the defaults
```

The PUT replaces every field: a field left out or null is not set and falls back to the default. Every problem in a request is listed in one 400. The settings are a resource of their own, not fields of the ingestion settings PUT, for the same reason as the question profile below.

**Recorded on the run.** Step 600 records the resolved settings in `gata_ingestion_runs.question_settings` on its first execution and keeps them through retries and `FAILED` refreshes, so a run's counts do not change under it. A `STALE` or `ALL` refresh from step 600 resolves them again: changing a project's counts and refreshing the project from step 600 applies them, trimming sets that are now too long without a model call and regenerating those that are too short.

## Generation (step 600)

`QuestionStepHandler` reads the run's chunks from step 400 and its question settings (see *Counts*). What to delete, trim, keep, and make is decided by `QuestionPlan`, without the database or the model; the handler carries it out. A chunk's count is its kind's count, and every rule below compares a chunk with its own count.

1. **Off.** With `perChunk` 0, or no selected kind with a count above 0, it deletes the run's question sets and returns done. The step stays in every step list; turning it on is a settings change.
2. **Audience.** The run records its question profile in `gata_ingestion_runs.question_profile_id` on its first execution and keeps it through retries and `FAILED` refreshes, so one document is written for one audience. A `STALE` or `ALL` refresh takes the project's current profile: selecting another profile and refreshing from step 600 is how a run changes audience.
3. **Selection.** Chunks whose kind has a count above 0 and whose text has at least `minTokens` tokens. Sets of chunks no longer selected are deleted.
4. **Redo.** A selected chunk's set is deleted and made again when it `FAILED` (failed sets are retried on every execution, as image and table descriptions are), when the refresh says so (`STALE`: another model or prompt version; `ALL`: written before the refresh was requested), or when it was asked for fewer questions than its count.
5. **Trim.** A `DONE` set asked for more than its count keeps its first that-many questions, and records the count as asked for, so raising the count later regenerates it.
6. **Reuse.** A chunk without a set gets a copy of the set of an earlier chunk of the same document with the same `embed_sha256`, model, and prompt version, when that set is `DONE` and was asked for at least the chunk's count. That many questions are copied, and `reused_from` names the source. A re-run of an unchanged document makes no chat calls. Chunks are rewritten by every step 400 attempt, so a refresh from step 400 or earlier finds sets only in earlier runs of the document, not in its own.
7. **Generate.** The remaining chunks, each asking for its count, on virtual threads behind the generator's fair semaphore of `max-concurrent-calls` permits. Each set is written in one transaction as it returns: the set row and its questions, replacing any earlier set of the chunk.

Deleting a question, by any of these paths or by deleting its chunk, deletes its `QUESTION` vectors in every space through the trigger `gata_chunk_questions_drop_vector`, so no vector outlives the question it was made from.

**Errors.** A chat server that is down stops the step with Retry; finished sets stay. An unusable answer (cut off twice, invalid JSON, no usable question) or a timed-out call is stored as a `FAILED` set with its time and tokens, each failed call is recorded in `gata_llm_failures` (`claude/step-outcomes.md`), and the step continues: the chunk is still found by its content. `gata.llm.items.max-consecutive-timeouts` chunks in a row timing out is a server problem and stops the step with Retry. A run without a recorded extraction profile fails.

**Progress and details.** One progress item per generated chunk. Details: extraction and question profile, model, prompt version, the count per kind, `minTokens`, where each setting came from (family, project, default, or recorded on the run), chunks, selected, skipped by kind and by length, generated, failed, reused, kept, trimmed, redone (failed, refresh, too few), deleted unselected, questions stored, output tokens, model time, duration.

### Prompt

The prompt has two parts. The **rules** are in the code and are the same for every project: they keep questions grounded in the passage, readable without it, and in the shape the schema and search expect. The **audience** comes from the project's question profile: who asks, what they ask about, and how they word it. A maintenance-manual collection and a law office's contracts share the rules and differ in the audience.

A project cannot replace the rules. They are what keeps a question from asking about something the passage does not state, which would match user queries the chunk cannot answer; the output format is what the parser and the stored sets depend on.

The model sees the chunk as it is embedded: the document line, the section path, the kind, and the text. It returns JSON through `LlmService.chatJson` with the schema below; the reasoning a model writes before answering is not stored.

```java
static final String SYSTEM_PROMPT = """
        You write the questions people ask when they look up information in a collection of \
        documents. You are given one passage from a document. Write questions that this passage answers.

        Who asks, and what they ask about:
        %s

        Rules:
        - Every question must be answered by the passage itself. Do not ask about anything the \
        passage does not state.
        - Write each question so it can be understood without the passage: name the subject, such \
        as the system, component, procedure, party, agreement, clause, or condition. Never use \
        pronouns such as "it", "this", or "they".
        - Cover each distinct fact, step, condition, limit, obligation, or warning in the passage \
        once. Do not repeat a question in other words.
        - Vary the length and form. Use the passage's own terms, codes, and numbers in some \
        questions and everyday wording in others.
        - Write words whole even where the passage splits them across a line ("mainte nance").
        - Put the questions the people described above are most likely to ask first.
        - Write questions only, no answers.
        - Write fewer questions than asked for when the passage does not support more.
        %s""";

/** Appended when the project gives example questions; they show style, not content to copy. */
static final String EXAMPLES = """

        Examples of how these people word questions (about other passages; do not copy them):
        %s
        """;

static final String USER_PROMPT = """
        Document: %s
        Section: %s
        Content type: %s

        Passage:
        ```
        %s
        ```

        Write up to %d questions that this passage answers.
        """;
```

Schema, built per call because `maxItems` is the requested count:

```json
{
  "type": "object",
  "properties": {
    "questions": {
      "type": "array",
      "minItems": 1,
      "maxItems": 10,
      "items": { "type": "string", "minLength": 10, "maxLength": 300 }
    }
  },
  "required": ["questions"],
  "additionalProperties": false
}
```

The prompt version is `PromptVersion.of(SYSTEM_PROMPT, EXAMPLES, USER_PROMPT, schemaWithoutCount, audience, examples)`. Selecting another question profile, or another version of it, changes the prompt version, so a `STALE` refresh from step 600 regenerates exactly the sets written with a different audience. The count is stored on the set, so changing a count is not a prompt change.

### Question profiles

The audience is kept the way extraction profiles are: a library of named, versioned YAML files per customer plus built-in ones, which a person lists, downloads, edits, saves under a new name or as the next version, and selects for a project.

**Built-in profiles.** One file each in `question-profiles/`, listed in `BuiltinQuestionProfiles.NAMES` and stored at startup. `technician` is the default. A built-in is a starting point: a project whose readers differ uses an adapted copy.

| Name | For |
|---|---|
| `technician` | Technicians, operators, and maintainers using equipment manuals on the job |
| `truck-technician` | Technicians and drivers using truck, engine, axle and transmission manuals |
| `auto-mechanic` | Mechanics repairing cars and light trucks from service manuals and bulletins |
| `electrician` | Electricians installing and servicing wiring, panels, motors and controls |
| `hvac-technician` | Technicians installing and servicing heating, cooling and refrigeration equipment |
| `it-administrator` | System and network administrators running servers, networks and software |
| `legal` | Attorneys and paralegals reviewing contracts, leases, and corporate agreements |
| `paralegal` | Paralegals preparing filings, managing deadlines and organizing case documents |
| `nurse` | Nurses using care protocols, drug references and device instructions at the bedside |
| `physician` | Physicians consulting guidelines, prescribing information and clinical studies |
| `pharmacist` | Pharmacists checking, dispensing and compounding medicines and advising on them |
| `pharmaceutical-representative` | Pharmaceutical representatives preparing accurate, on-label product discussions |
| `human-resources` | HR staff and managers answering questions from policies, handbooks and benefit plans |

The files look like this:

```yaml
# question-profiles/technician.yaml (built-in)
name: technician
description: Technicians, operators, and maintainers using equipment manuals on the job
audience: >
  Technicians, operators, and maintainers of shipboard and industrial equipment who use
  technical manuals on the job. They ask how to perform a procedure, what a setting, torque,
  limit, or part number is, what a fault or indicator means, which login level or
  qualification a task needs, where a control is, and what to do when something fails.
  They write short, direct questions and use the manual's codes and part numbers.
examples:
  - What torque is applied to the PME hinge bolts?
  - How do I recover the platform from a down overtravel condition?
  - Which login level can use the NOFLY bypass on an upper stage elevator?
```

```yaml
# question-profiles/legal.yaml (built-in)
name: legal
description: Attorneys and paralegals reviewing contracts, leases, and corporate agreements
audience: >
  Attorneys and paralegals reviewing contracts, leases, and corporate agreements. They ask
  what a party is obligated or permitted to do, under what conditions an obligation applies
  or ends, what the deadlines, notice periods, amounts, and caps are, how a term is defined,
  which law governs, and what happens on breach or termination. They name the agreement and
  the parties and use defined terms as the document capitalizes them.
examples:
  - What notice period does the tenant have to give before terminating the Master Lease?
  - Is the Supplier's liability under the Services Agreement capped, and at what amount?
  - Which state's law governs disputes under the Asset Purchase Agreement?
```

| Field | Meaning |
|---|---|
| `name` | Lowercase letters, digits, `.`, `_`, `-`; unique per owner together with the version |
| `description` | Which collections the profile is for, shown when choosing one |
| `audience` | Who asks, what they look up, how they word it; 1 to 1,500 characters. It describes people, not output: rules and format are fixed in the code |
| `examples` | Up to 5 questions as those people write them, about any document. They set the wording better than a description does; the prompt says not to copy them |

```java
/** A parsed question profile; the YAML it came from is stored as written. */
public record QuestionProfile(String name, String description, String audience, List<String> examples) {

    public static final int MAX_EXAMPLES = 5;
    public static final int MAX_AUDIENCE_CHARS = 1500;

    public QuestionProfile {
        audience = audience == null ? "" : audience.strip();
        if (audience.isEmpty() || audience.length() > MAX_AUDIENCE_CHARS) {
            throw new IllegalArgumentException("audience must be 1 to " + MAX_AUDIENCE_CHARS + " characters");
        }
        examples = examples == null ? List.of()
                : examples.stream().filter(e -> e != null && !e.isBlank()).map(String::strip).toList();
        if (examples.size() > MAX_EXAMPLES) {
            throw new IllegalArgumentException("examples: at most " + MAX_EXAMPLES);
        }
    }

    /** The system prompt with this audience; the examples block is added only when there are examples. */
    public String systemPrompt() {
        String shown = examples.isEmpty() ? "" : EXAMPLES.formatted(
                examples.stream().map(e -> "- " + e).collect(Collectors.joining("\n")));
        return SYSTEM_PROMPT.formatted(audience, shown);
    }
}
```

**Storage.** `gata_question_profiles` has the columns of `gata_extraction_profiles`: `id` (UUIDv7, a version), `customer_id` (null for built-ins), `name`, `version`, `description`, `source` (the YAML as submitted, comments included), `definition` (parsed, JSONB), `sha256` of the source, `builtin`, `created`. Rows are never changed; saving changed YAML under an existing name adds the next version, and saving the same YAML again returns the existing version. Built-ins are loaded from the classpath (`question-profiles/*.yaml`) at startup.

The project's choice is `question_profile_id` in `gata_project_ingestion_settings`: a profile version, so a later edit of the profile does not change the project until it is selected. Null means `gata.questions.default-profile`. Step 600 records the version it uses on the run (see *Generation*), and each set records it too.

**API**, matching the extraction profile endpoints:

```
POST   /api/v1/customers/{customerId}/question-profiles        YAML body: 201 new version, 200 same YAML saved before
GET    /api/v1/customers/{customerId}/question-profiles        built-ins and the customer's own, newest version of each
GET    /api/v1/question-profiles                               built-ins only
POST   /api/v1/question-profiles/validate                      YAML body: every problem listed, nothing saved
GET    /api/v1/question-profiles/{profileId}                   one version, parsed, with the system prompt it produces
GET    /api/v1/question-profiles/{profileId}/source            the YAML as stored, to download and edit
GET    /api/v1/projects/{projectId}/question-profile           the project's profile, or the default, with its query instruction
PUT    /api/v1/projects/{projectId}/question-profile           {"profileId": "..."} or {"name": "legal"}
DELETE /api/v1/projects/{projectId}/question-profile           back to the default
```

The project's choice is a resource of its own, not a field of the ingestion settings PUT: that PUT replaces every field it carries, so a client setting a hold point would have to repeat the question profile or silently return the project to the default.

To start from a built-in: download its source, change `name` and the text, POST it as the customer's profile, and select it. Selecting by name takes the newest version visible to the project's customer, the customer's own before a built-in of the same name, and stores that version's id; selecting by id pins an exact version. Any profile visible to the customer is accepted. The project's profile is shown next to its query instruction: both describe the same users, one sentence for the embedding model and one paragraph for the chat model, and seeing them together keeps them consistent.

A profile that a project or run references cannot be deleted, as with extraction profiles.

Answers are cleaned before they are stored: whitespace collapsed, a leading number or bullet removed, exact duplicates (ignoring case) dropped, order kept. A set left empty is `FAILED`.

### gata_chunk_question_sets

One row per chunk that was given questions.

| Column | Meaning |
|---|---|
| `chunk_id` | `gata_chunks.id`, primary key, `ON DELETE CASCADE` |
| `ingestion_run_id` | Copied from the chunk, for the step's queries |
| `status` | `DONE` or `FAILED` |
| `requested` | The chunk's count when the set was made |
| `generated` | Questions stored |
| `question_profile_id` | Question profile version whose audience the set was written for |
| `model`, `prompt_version` | What made the set |
| `duration_ms`, `prompt_tokens`, `output_tokens`, `reasoning_chars` | Model time, tokens, and reasoning length; 0 and null for a copied set |
| `reused_from` | Chunk of an earlier run whose set was copied; null when the model was called. No foreign key: the earlier run may be deleted |
| `error` | Why a `FAILED` set failed |
| `created` | When the set was written |

### gata_chunk_questions

| Column | Meaning |
|---|---|
| `chunk_id` | `gata_chunk_question_sets.chunk_id`, `ON DELETE CASCADE` |
| `question_no` | 1..n, most likely first; equals `variant_no` of the question's vector |
| `question` | The question |
| `question_sha256` | SHA-256 of `question`, for vector reuse |

Primary key `(chunk_id, question_no)`. Deleting a chunk deletes its set and questions; step 600 deletes the matching `QUESTION` vectors itself, because a vector row references the chunk, not the question.

### Model

Questions are written by the configured chat model (`gata.llm.chat`, `gemma-4-31B-it-Q3_K_M`), the one that writes table descriptions. Writing questions about a passage of a few hundred tokens is reading and following instructions, not long reasoning, and a second model would compete with the chat, vision, and embedding models for the same GPU. Each set records its model and prompt version, so another model is a configuration change followed by a `STALE` refresh from step 600.

### Preview

```
GET  /api/v1/chunks/{chunkId}/question-preview?profileId=...&perChunk=10
POST /api/v1/chunks/{chunkId}/question-preview?perChunk=10     YAML body: an unsaved question profile
GET  /api/v1/projects/{projectId}/question-preview/sample?perKind=6
```

The first two return the questions the current model writes for the chunk, with the model, prompt version, time, prompt and output tokens, and the length of the model's reasoning, and store nothing. Without `profileId` the GET uses the project's selected profile; without `perChunk`, the count step 600 would ask for the chunk's kind, resolved from the run's extraction profile and the project's current settings. Each response also says (`questionStep`) whether step 600 would generate for the chunk and, if not, why (questions off, kind not selected or counted 0, text below `minTokens`), with the settings and where each comes from. The sample returns up to `perKind` random active chunks of each kind, because a plain random sample of a manual is mostly text and table rows.

`gata-in questions preview --project <id or Customer/Project>` previews a sample and writes the chunks, their passages, and their questions to a Markdown file with a checkbox per question, and the average time and output tokens per chunk. This is how a profile is tuned and a model judged before a collection is processed: try a draft on a few chunks with the POST, save the one that reads right, and select it.

### Adding questions to finished runs

A run that finished with step 600 off is caught up with a refresh:

```
POST /api/v1/runs/{runId}/refresh?fromStep=600&mode=STALE
```

The refresh runs steps 600, 700, and 1000 again. Step 600 generates sets only for chunks that have none. Step 700 keeps every content vector and embeds only the new questions. The run stays the document's active run throughout, so its chunks stay searchable, and each question vector is searchable as soon as it is stored. The resolved settings must have a count above 0 for some kind when the refresh runs.

`POST /api/v1/projects/{projectId}/refresh?fromStep=600&mode=STALE` requests the refresh for the active run of every document in the project, so a collection gets its questions without a call per run. Each run is requested on its own, with the same checks as the single-run refresh. A document is skipped, with its reason, when it has no completed run yet, when its run is not `DONE` or `FAILED`, or when its document type's step list lacks `fromStep`; the other runs go ahead. The call answers 202 with the project, step, mode, the number of documents, the runs requested (run, document, file name) and the documents skipped (document, file name, run or null, reason). It answers 404 for an unknown or deleted project and 400 for `mode=NONE` or a step at or before parsing; `fromStep` has no default. Repeating the call later picks up the runs that were skipped as busy. The worker then processes the requested runs like any pending run, so a large project takes as long as its question generation does (hours per manual with a 31B model on one GPU).

## Embeddings (step 700)

`EmbeddingStepHandler` embeds questions with the chunks: pending rows are content vectors and question vectors that do not exist yet.

- **Input.** A question is embedded alone, through the space's document template. The query instruction belongs to the project and changes without re-embedding anything; embedding questions with it would tie stored vectors to it.
- **Row.** `variant = 'QUESTION'`, `variant_no = question_no`.
- **Reuse.** A question vector is copied from any earlier question with the same `question_sha256` in the same space: a vector depends only on its text and the space, so a question shared by two chunks or two documents is embedded once.
- **Budget and checks.** The same as for content: token budget, finite values, normalization.
- **Complete.** The step completes when every chunk has its content vector and every stored question its vector. `gata_run_embeddings` counts content and question vectors together in `vectors`, `embedded`, `reused`, and `kept`, and records `questions` and `question_vectors` apart.
- **Activation.** A space is activated only when every active chunk and every question of an active chunk has its vector in it; the backfill embeds both.

### Indexes

Each space has two partial HNSW indexes, created and dropped by `EmbeddingSpaceService`:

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

With 10 questions per chunk, content is one row in eleven. One index over both would make a content search walk about eleven times as many entries to find its `k`; two indexes hold the same rows in total and each search reads only its own.

## Search

Content and question vectors are two retrievals, fused with keyword search by weighted reciprocal rank fusion:

```
score(chunk) = 1 / (k + contentRank) + w_question / (k + questionRank) + 1 / (k + keywordRank)
```

A chunk absent from a list gets nothing from it. A chunk found by its content and its questions scores from both, so a question the chunk does not really answer cannot promote it alone.

**Question retrieval.** One chunk has several questions, and a query near one of them is usually near several, so `ChunkSearchRepository.questions` fetches `candidates × question-overfetch` rows and keeps each chunk once, at its closest question, before ranking:

```sql
WITH hits AS MATERIALIZED (
    SELECT e.chunk_id, e.variant_no,
           e.embedding::halfvec(1024) <=> CAST(:query AS halfvec(1024)) AS distance
    FROM gata_chunk_embeddings e
    WHERE e.space_id = 1 AND e.active AND e.variant = 'QUESTION'
      AND e.project_id = ANY (CAST(:projects AS uuid[]))
      AND e.variant_no <= :maxQuestions
    ORDER BY e.embedding::halfvec(1024) <=> CAST(:query AS halfvec(1024))
    LIMIT :rows
), best AS (
    SELECT DISTINCT ON (chunk_id) chunk_id, variant_no, distance
    FROM hits
    ORDER BY chunk_id, distance, variant_no
)
SELECT b.chunk_id, b.variant_no, b.distance, q.question
FROM best b
LEFT JOIN gata_chunk_questions q ON q.chunk_id = b.chunk_id AND q.question_no = b.variant_no
ORDER BY b.distance, b.chunk_id
LIMIT :chunks
```

`hits` is materialized so the grouping cannot be pushed into the index scan. The question text is joined after the reduction, for the rows returned only. `ChunkSearchRepository.content` is the same scan with `variant = 'CONTENT'` and no grouping. `variant` is a literal in both, so each matches its own index. `hnsw.ef_search` is raised to the rows asked for, up to pgvector's limit of 1000.

One query vector serves both retrievals: questions are embedded as documents, so the query meets them as it meets chunk text. With several query instructions among the searched projects, each instruction group is searched with its own vector and the groups' lists are merged by distance.

**Candidates.** Each list contributes `k × candidates` chunks when it is fused (HYBRID, and VECTOR with questions) and `k` otherwise.

**The weight.** With `rrfK` 60, a chunk found only through a question at rank 1 scores like content rank:

| `question-weight` | Content rank equal to a question-only rank 1 | Effect |
|---|---|---|
| 1.0 | 1 | Questions count as much as content |
| 0.9 | ~8 | Question-only chunks still reach the top 10 |
| 0.8 | ~16 | Questions mostly reorder content hits |
| 0.5 | ~62 | Questions only reorder chunks that content search found |
| 0 | — | The question scan does not run |

**Modes.**

| Mode | Lists | `score` |
|---|---|---|
| `VECTOR` | Content and questions, fused | Fused reciprocal rank, higher is better |
| `VECTOR`, weight 0 or no question found | Content | Cosine distance, lower is closer |
| `KEYWORD` | Keywords | BM25 in [0, 1) plus code matches |
| `HYBRID` | Content, questions, keywords, fused (questions left out at weight 0) | Fused reciprocal rank |

A project without questions therefore searches exactly as it did without them: no question is found, and `VECTOR` stays content distance.

**Request.** `POST /api/v1/search` takes `questionWeight` (0 to 1, default `gata.search.question-weight`) and `maxQuestions` (1 to 20, default all) next to `query`, `projectIds`, `mode`, and `k`. The response states the `questionWeight` and `maxQuestions` it used.

**Results.** `SearchHit` carries `contentRank`, `questionRank`, `keywordRank` (0 where the list did not rank the chunk), and `matchedQuestion`: the text of the chunk's closest question when the question list ranked it, so a result shows how it was found.

## Evaluation

`POST /api/v1/search/evaluate` takes `questionWeights` and `maxQuestions` lists next to `modes`, and scores every setting of the grid they form:

```yaml
modes: [VECTOR, KEYWORD, HYBRID]
questionWeights: [0, 0.8, 0.9, 1.0]   # default gata.search.question-weight; at most 8
maxQuestions: [5, 10]                 # default 20, every stored question; at most 4
```

A setting is named by its mode, weight, and count: `HYBRID w0.9 q10`. Weight 0 searches no questions, so it is one setting per mode (`VECTOR w0`, `HYBRID w0`) and is the content-only baseline; `KEYWORD` is one setting. The grid above has 15 settings.

Each question of the set is retrieved once. The query is embedded once, content and keywords are read once at the hybrid candidate depth, and questions once per count, because a chunk's closest question among its first 5 is not its closest among all of them. Every setting is ranked from those lists, so all settings are compared on the same candidates. `maxQuestions: 5` measures what a tablet release with 5 questions per chunk would retrieve.

The report has one summary per setting (hit rate at 1, 3, 5, 10 and k, MRR, questions missed), and for each question the rank of its first relevant chunk and the top 3 hits per setting, each with the generated question that matched it. The context records the grid, k, `rrfK`, the space, the query instruction hashes, and the chunker versions.

`gata-in search evaluate --set <file>` posts a set and saves `<date>-<name>.json` with the full report and `<date>-<name>.md` with a table of settings by MRR, each against its mode's weight 0, and the questions whose rank differs between the best question setting and content only, with the question that matched.

A set made of stored questions carries `excludeOwnQuestion: true`, the holdout described in *Reading stored questions*; the report echoes it.

## Reading stored questions

Stored questions are ready-made test material: each was written from one chunk, so the question and that chunk's pages make an evaluation question without anyone writing it. Three read-only calls return them, as JSON or as an evaluation set that `POST /api/v1/search/evaluate` takes unchanged. Package `net.peaxy.gata.intake.questions.read`.

```
GET /api/v1/projects/{projectId}/questions/sample?n=50&seed=42&kinds=TEXT,TABLE_DESCRIPTION&maxQuestionNo=3&distinctChunks=true&documentIds=...&format=json|evaluation
GET /api/v1/documents/{documentId}/questions/summary?runId=
GET /api/v1/documents/{documentId}/questions?limit=500&after=<cursor>&runId=&format=json|evaluation
```

They are part of the regular API, not the development API, because building an evaluation set belongs to the release workflow and must work with a customer key on a deployment where `/api/v1/dev` is off. The sample needs `READ` on the project, the document calls `READ` on the document's project. `V1_15` adds `gata_chunks_project_active_ix` (`project_id, kind` over active chunks), so the sample reads only the project's chunks.

| Parameter | Rule |
|---|---|
| `n` | 1 to 1,000, default 50 |
| `seed` | Any long; absent, the server picks one below 2^53 and returns it |
| `kinds` | `ChunkKind` names in any case, comma-separated; absent means all. An unknown kind is a 400 that lists the kinds there are |
| `maxQuestionNo` | 1 to 20, default 20: only questions numbered up to N, the meaning `maxQuestions` has in search and `maxQuestionsPerChunk` in a release |
| `distinctChunks` | Default true: at most one question per chunk |
| `documentIds` | Optional; each must be a document of the project, else 400 |
| `runId` | A run of the document, else 400; absent means the active run, and a document without one is 404 |
| `limit` | 1 to 2,000, default 500; at most 1,000 with `format=evaluation` |
| `after` | The cursor from the previous page |
| `format` | `json` (default) or `evaluation`; anything else is 400 |

### Sample

A sample is drawn from the project's active chunks, the ones search sees. The order is `md5(seed || ':' || chunk_id || ':' || question_no)`, never `random()`, so a seed always returns the same questions in the same order, and a smaller `n` with the same seed is the start of a larger one: a fixture can be drawn again and checked into a test. A sample taken without a seed returns the seed the server picked, below 2^53 so a JavaScript client reads it back exactly, and can be drawn again with it.

With `distinctChunks`, chunks are ordered by a draw of their own and each brings its question with the lowest draw. Four paraphrases of one chunk are one test counted four times, and ordering chunks by their best question's draw would favour chunks with more questions. With `distinctChunks=false` every question takes part on its own.

The answer is `QuestionSample`: the project, the seed, `n`, the number returned (fewer when the filters leave fewer), and the questions. Each `StoredQuestion` has its chunk, document and file name, ordinal, kind, section path (null when empty), page labels, number, text, model and prompt version.

### Export of a document

The summary tells what an export will hold before it is read: the run, whether it is the active one, chunks, chunks with questions, questions, failed sets, the same per kind, questions per question number, and the models and prompt versions with their set counts. More than one model or prompt version means a refresh rewrote only some sets.

The questions come in pages ordered by `(ordinal, question_no)`. Each page's `next` is an opaque cursor, base64url of `v1:<run>:<ordinal>:<questionNo>`, and is null on the last page. The cursor names a row, not an offset, so a `STALE` refresh rewriting sets during the export neither skips nor repeats questions. It also names the run, so an export stays on one run even if another becomes active meanwhile. With `after`, a `runId` other than the cursor's is 400, and so is a cursor of another document's run. The cursor is not signed: a made-up one can only name a run of the document in the path, which `runId` could name anyway. The page query repeats `c.ordinal >= :afterOrdinal` beside the row comparison, so the read of `gata_chunks_ordinal_uk` starts at the page.

There are no totals on the pages: a count per page would cost a query per page, and the summary gives it once.

### Evaluation output

`format=evaluation` answers `application/yaml` (written by `EvaluationExport`):

```yaml
# sample of Peterbilt Trucks/Service Manuals, seed 42, n 50, kinds TEXT,TABLE_DESCRIPTION, maxQuestionNo 3
# excludeOwnQuestion: each question was written from its chunk and is embedded in ...
projects: [0195f0c2-7a1e-7c3d-9b2a-5e8f1d2c4a6b]
excludeOwnQuestion: true
questions:
  - id: 0195f3a1-2b4c-7d8e-9f01-23456789abcd:2
    group: TABLE_DESCRIPTION
    question: What torque is applied to the drain plug on the Peterbilt 579 rear axle?
    expect:
      pages: ["6-11"]
      documents: [Peterbilt-579-Service.pdf]
```

| Field | Value | Reason |
|---|---|---|
| `id` | `<chunkId>:<questionNo>` | Unique and traceable through the API. A chunk id prefix would not do: UUIDv7 ids start with a millisecond timestamp that chunks of one run share |
| `group` | The chunk's kind | The report's per-group summaries then split the scores by kind |
| `expect` | `pages` = the chunk's page labels; without labels, `sections` = its section path; with neither, the document alone. Always `documents` = its file name | A chunk answers when it matches any of pages, sections or contains, so adding the section next to the pages would accept the whole section. The document alone is exact for an uploaded image (one `FIGURE` chunk) and lenient only for authored text before its first heading. Pages are lenient too: a neighbouring chunk on the same page counts |
| `excludeOwnQuestion` | `true` | See *Holdout* |

Comment lines name the project or document, the run, the seed and filters, and on a page the next cursor or that it is the last; newlines in names are replaced, so a file name cannot start a YAML line. YAML has no field for the cursor, so a page also returns it in the response header `Gata-Next-Cursor`. A page holds at most 1,000 questions, the most `/search/evaluate` takes (`EvaluationExport.MAX_QUESTIONS` equals `EvaluationService.MAX_QUESTIONS`), so every page is a set of its own and nothing needs to merge YAML.

### Holdout

A stored question is also a `QUESTION` vector of its chunk. Searched as a query, it finds its own vector at distance about 0, and its chunk ranks first through the question list whatever retrieval is worth. `excludeOwnQuestion: true` holds it out: each question's search of the question list ignores stored questions whose `question_sha256` equals the SHA-256 of the question's UTF-8 text (stripped), the same hash the column holds.

- Every stored question with that exact text is held out, in any chunk: two chunks sharing a question word for word share its vector, found at distance 0 in both.
- The chunk's other questions still count. A chunk found through another of its own questions is a fair hit.
- Content and keyword lists are not affected, so `w0` and `KEYWORD` settings score the same with and without it.

The holdout is applied after the HNSW scan, in the reduction to one row per chunk, by a statement of its own (`ChunkSearchRepository.questionHoldoutSql`). `gata_chunk_embeddings` has no `question_sha256`, and joining the questions inside the scan would break the index plan; both statements share the scan text (`questionHits`), so the plan is the same. The holdout reads each scanned hit's question by primary key, a cost ordinary searches do not pay, so `POST /api/v1/search` keeps its own statement:

```sql
, best AS (
    SELECT DISTINCT ON (h.chunk_id) h.chunk_id, h.variant_no, h.distance, q.question
    FROM hits h
    LEFT JOIN gata_chunk_questions q ON q.chunk_id = h.chunk_id AND q.question_no = h.variant_no
    WHERE q.question_sha256 IS DISTINCT FROM CAST(:exclude AS char(64))
    ORDER BY h.chunk_id, h.distance, h.variant_no
)
```

`IS DISTINCT FROM` keeps a hit whose question row was deleted after the scan, as search keeps it. Dropping a few of the overfetched rows changes nothing that matters.

A project's stored evaluation set, the release baseline, never uses the holdout: `ReleaseService` stores the set without it, because GATA-CHAT cannot hold questions out of its own retrieval and its scores are compared with that baseline.

### What the scores mean

Scores from generated questions are an upper bound. The prompt tells the model to use the passage's own terms, codes and numbers, so the questions share wording with their chunks far more than a technician's questions do: content vectors and keywords find them easily, and the chunk's other questions are close paraphrases that the holdout leaves in. They are good for comparing settings with each other on the same set, for regression tests (a fixed seed in a fixture), and for finding chunks that nothing retrieves. How well search serves real users is measured by hand-written sets and, later, by GATA-CHAT feedback. A set file can mix generated and hand-written questions, with groups to keep their scores apart.

### gata-in

```powershell
gata-in questions sample --project "Peterbilt Trucks/Service Manuals" --n 100 --kinds text,table_description --seed 42
gata-in search evaluate --set sample-service-manuals-s42.yaml
gata-in questions export --document <document-id>                     # questions-<file name>.yaml, -1, -2 … per 1,000
gata-in questions export --document <document-id> --format json --run <run-id>
```

`questions sample` picks a seed when none is given (below 2^53, as the server would) and prints it, so every file can be drawn again; the default file name carries the project's name and the seed. `questions export` prints the summary, reads every page of the summary's run, and writes one evaluation set per page, or one JSON file. When the files hold another count than the summary's (a refresh rewrote the run meanwhile), it warns and exits 1.

## Releases to GATA-CHAT

A release carries `gata_chunk_questions` and the `QUESTION` vectors with `question_no ≤ maxQuestionsPerChunk`, and its manifest records `maxQuestionsPerChunk`, the model, and the prompt version. GATA-CHAT ignores `question-weight` when the release carries no questions.

## Open points

- **Question filtering.** Every question and its chunk have vectors, so a question whose cosine to its own chunk falls below a threshold could be dropped at step 700 as one the chunk does not answer. Measured against the evaluation set before it is used.
- **Near-duplicates.** Questions of one chunk that are nearly identical in embedding space could be pruned to keep the index smaller.
- **Header with the question.** Embedding the question after the chunk's document line could help questions that name the system only loosely; the prompt's rule to name the equipment is meant to make that unnecessary.
- **Summaries.** Section and chapter summary chunks can get questions through `kinds` once they exist.
