# Retrieval fixes

Three faults the evaluation of 2026-12-24 found (`claude/baseline-results.md`), fixed so that the documents are refreshed once. The keyword fix comes first because it needs no refresh and can be measured at once.

## 1. Evidence

| Fault | Evidence |
|---|---|
| A chunk does not say what it is about | The document line of 8 of the 15 manuals names no truck or component: five read "OPERATOR'S MANUAL", two "AXLES", one "MAINTENANCE". On the 46 questions that name a truck, `STRUCTURE VECTOR` finds 13 in the top 5 and `SIMPLE VECTOR`, whose header is the file name, 21 |
| Keyword search needs every word | `websearch_to_tsquery` joins words with AND; 37 of 68 questions get no keyword result |
| Index and back-cover text ranks first | First hit for 12 of 68 questions on L4, through its predicted questions; never on L0 |

## 2. Stage 1: keyword search for full questions (built)

- `KeywordSearch`: a chunk matches with any word of the query, ordered by BM25, so a word in every chunk ("Peterbilt") counts far less than "caging". `claude/chunking.md`, *Search*, describes it.
- A quoted phrase must hold and a `-word` must not; the other words only order the result. Codes add 1 each.
- One statement serves `ChunkSearchRepository` and `BaselineSearchRepository`: a better keyword search helps simple RAG too.
- No migration, no refresh, no rebuild of the baselines.
- Checked: the statement on Postgres 16 with small tables of the same columns (full questions, phrases, exclusions, codes, stop words only, stray punctuation, equal scores on both tables, 20,000 chunks), and `KeywordSearchTest`. `BaselineSearchRepositoryTest` runs with the integration tests.
- Done when the 68 questions are scored again and every one has keyword results.
- `SIMPLE` chunks hold the file name as one word (`model_520_operators_manual.pdf`), so keyword search does not find "520" in it; its vectors do see the name. Stated with the results, because stage 2 gives GATA the name in words.
- Scores of a project's stored evaluation set change with this. GATA-CHAT compares its own with them, so its keyword search follows the same rules.

## 3. Stage 2: what a document is about (built)

- `DocumentLine` writes the first line of every chunk header: the subject, else the file name in words, then the printed id and title without repeats. `claude/chunking.md`, *Header*, has the rule. Step 400 and the `STRUCTURE` baseline share it.
- A document with a printed id gets no file name in its line: the id names it already, so its chunks and vectors stay as they are.
- `gata_documents.subject` (`V1_30`) with `GET`, `PUT` and `DELETE /api/v1/documents/{documentId}/subject`.
- `Chunker.VERSION` stays 1: the packing rules are the same, and the refresh that applies the new line already makes the baselines stale.
- Two of the 15 manuals need a subject, because neither file name nor title says what they cover: `md_opman_y53-6113-1a1_print_1.pdf` (models 535, 536, 537 and 548) and `lfna220covers_-en.pdf`.
- `SIMPLE` keeps the plain file name: that is what a simple pipeline has. A subject typed by a person is part of GATA's setup work, so results are reported without subjects first, then with them.
- Checked: `DocumentLineTest`, `DocumentSubjectServiceTest` and `BaselineIndexerTest` against stand-ins; the migration twice on Postgres 16. `DocumentSubjectAccessTest` runs in the build.

## 4. Stage 3: index and back-cover text

- The back cover (page 312 of `md_opman`: company, P.O. box, city, driver resources address) is the first hit for 7 of the 68 questions, through its predicted question "What is the website for Peterbilt driver resources?". Its text is a true answer to that question, so the chunk stays searchable by content and keywords; what goes is its predicted questions.
- Rule: step 600 writes no questions for a chunk with no sentence in it (no line that ends as one and has several words), as it already skips chunks under `minTokens`.
- Index: pages 304 to 310 of `md_opman` are the first hit for 2 questions. The text layer runs the entries together ("Tachometer 48 Telltales 48 Tires 266 Trailer Charge 139"), so there are no lines to go by. A paragraph is an index when it holds many entries of words followed by a page number of the document ("Fifth Wheel 156–158", "Turn Signal 96, 97") or by "See" and another entry, has no sentence, and its entries are in alphabetical order. It becomes `Navigation`, which profiles already exclude.
- Alphabetical order is what tells an index from a specification list or a parts table, whose words are also followed by numbers. The lubrication index on pages 278 and 279 is a table and stays.
- The index is at the end of a document, so the rule looks only at paragraphs after the last section with sentences.
- Tests on the text found, and on lists and tables ending in numbers that must stay.

## 5. Stage 4: one refresh

1. Pin `peterbilt-manuals`; set subjects only after the first scoring.
2. `POST /projects/{id}/refresh?fromStep=310&mode=FAILED`, or `fromStep=300` when step 300 has gaps. Changed headers mean new vectors and new predicted questions for every chunk: hours of chat-model time.
3. Check the document lines and headings, build the baselines, score the 68 questions.

## 6. Stage 5: the proposal's numbers

- About 60 new questions, written like the first set, checked against the PDFs, and not read by anyone changing GATA. The first 68 found the faults, so they can only show progress.
- Fixed before scoring: the questions, the profile, the code, and the headline, which is right page in the top 5, `SIMPLE HYBRID` against `HYBRID w0.9 q10`, with gained, lost and the sign test.
- Reported whatever the result.
