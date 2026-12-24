# Chunk quality

What GATA does to a document's text and structure, beyond packing chunks (`claude/chunking.md`), so retrieval finds the right chunk and a retrieval application can follow it to what it points to. Seven parts:

| Part | Problem it solves | Where |
|---|---|---|
| Project language | The French half of a bilingual manual doubles the model work and competes in English search | `LanguageFilter` in `StructureBuilder.build`, steps 310, 320 and 400 |
| Letter-spacing repair | Spaces a PDF's text layer put inside words ("e ng i n e sta rti ng") break vectors and the keyword index | Step `reread_text` (205), `LetterSpacingRepair` in `StructureBuilder.build` |
| Split-word repair | Words broken by a line-end hyphen ("STA-TOR") are missed by vectors and the keyword index | `TextRepair` in `StructureBuilder.build`, model decisions by `SplitWordJudge` |
| Cross-references | "perform 6-4.2", "see Table 7-8" are plain text, so GATA-CHAT cannot fetch the target | `ReferenceFinder`, step 400 |
| Section names | Bound-in vendor manuals have headings that are only a label ("APPENDIX K"), so their chunks compete with every other "Removal" | `SectionNamer` in `StructureBuilder.build` |
| Section tree | A hit can be expanded to its whole procedure or its parent | `SectionRows`, step 400 |
| Context lines | Chunks deep in a long procedure don't say what they are about | Step 500, off by default |

The split-word repair and the naming run inside `StructureBuilder.build`, so steps 300, 320 and 400 see the same headings. The letter-spacing repair and the split-word rule `SPELLED` need the spelling dictionary, which step 400 passes; steps 300 and 320 and the extraction preview see the text as step 205 left it. The language filter runs first, for the steps that belong to a run and store tables or chunks (310, 320, 400); step 300 and the extraction preview see the whole document.

## Project language

A project holds documents in one language, English unless `gata_project_ingestion_settings.language` says otherwise (`en`, `fr`, `es`, `de`, `it`, `pt`). What a document has in another language is left out before tables are read and described and before chunking.

The language is recorded on the run (`gata_ingestion_runs.language`) when the run is created and by a refresh from step 400 or earlier, so steps 310, 320 and 400 leave out the same content. A refresh from a later step keeps it, because the chunks stay. A run without a recorded language is read as English.

### Telling the language

`LanguageDetection` compares the six languages with Lingua (offline, models in the jar). Lingua scores them relative to the best one, which always has 1.0, so a score says nothing alone. A text is in another language when the project's language scores at least `min-gap` below the best. Every doubt keeps the text:

- Fewer than `min-letters` letters: never judged. Part numbers, names and short labels stay.
- Mixed text: kept when a sentence or a side of a slash with at least `part-min-letters` letters reads as the project's language ("Steer Axle / Essieu directeur - Operator's Manual"). An English heading that runs into French without punctuation can be lost with it.
- Letter-spaced text of the project's language keeps its language, so the filter can run before the letter-spacing repair.

That a text is in another language is reliable; which one is less so between close languages, so a short Spanish phrase may be counted as Portuguese.

### What is left out

| Content | Rule |
|---|---|
| Prose, admonitions | Judged one by one |
| Lists, contents entries | Judged as a whole, then line by line |
| Short texts | Judged together when their section lost text and has no longer text in the project's language |
| Tables | Left out when caption, cells and footnote together are in another language. Kept when the caption, a column, or a quarter of the rows read as the project's language, so a bilingual table keeps both halves |
| Sections | Left out when the filter leaves them empty |
| Figures | Kept. A caption in another language is cut to its label ("Figure 3"), so references to it resolve |
| Code, equations, section titles | Kept |

A French section with figures therefore stays, with its French title and the figures. Step 300 describes the figures of every section.

The letter-spacing repair runs only in English projects, because its dictionary is English.

A document with nothing in the project's language is in the wrong project. The required step `check_language` (215) fails it with `Document is fr, project is en`, before images and tables are described. Step 400 makes the same check for runs that did not pass through step 215.

### Reporting

The details of steps 215 and 400 carry `language`:

```json
{ "project": "en",
  "dropped": { "fr": { "texts": 212, "tables": 6, "letters": 31480 } },
  "captionsCut": 9, "sectionsDropped": 34, "sections": ["Lubrification", "Inspection"] }
```

`sections` holds the first 20 headings. A section left out with its subsections counts and is named once.

Settings `gata.language.*`: `min-letters` (30), `min-gap` (0.10), `part-min-letters` (15). A higher `min-gap` keeps more text of other languages; a lower one starts to lose letter-spaced text of the project's own.

`claude/scripts/other-language-chunks.sql` lists the documents whose active TEXT chunks still hold French or Spanish.

## Letter-spacing repair

Some PDFs place glyphs one at a time, and MinerU's reading of their text layer breaks words apart ("I n cold weathe r, fast e ng i n e sta rti ng"). Two repairs fix it, in order.

### Step `reread_text` (205)

PDFs only, optional. Each paragraph, title, index entry and page-furniture block is read again with PDFBox inside its MinerU box. PDFBox's text replaces MinerU's when both have the same letters with whitespace removed and PDFBox's has no more word pieces, so a replacement can change spacing but never a character, value or part number. The replacements are stored under the run's prefix (`textlayer/replacements.json`) and applied when the content list is loaded, so every later step reads them; MinerU's output stays as delivered (`claude/mineru4-upgrade.md`, section 2a).

`GET /api/v1/documents/{documentId}/text-layer-check` shows MinerU's and PDFBox's text side by side with what the step would replace, without changing anything.

### `LetterSpacingRepair` (step 400)

What step 205 leaves is repaired in `StructureBuilder.build`, before the split-word repair, in documents with line breaks. Only spaces are removed; letters never change, so a name cannot become another word.

- **Word test.** The spelling dictionary (SCOWL en_US through Lucene's Hunspell, `gata.spelling.dictionary`), the project's words, and the document's own names: words the dictionary lacks, of 5 letters or more, printed cleanly at least twice. Words of one or two letters count only when they are common function words ("a", "in", "to"), because the dictionary lists every letter and fragments such as "ca" and "ti".
- **Which texts.** A text whose words are at least 25% fragments (up to three letters, not known), with at least 8 words. When at least 30% of a document's longer texts are like that, every text of it with a fragment is repaired, headings and short list items included. Clean documents are not touched.
- **Tokens and clauses.** A token is letters only, with an apostrophe or a single hyphen inside ("anti-lock"); opening and closing punctuation may only start or end a joined word. Tokens with digits, slashes or markup stand alone, so values and part numbers stay as printed. Text is read clause by clause, up to `, . ; : ! ?`.
- **Readings.** Neighbouring pieces join only into known words. A piece of three letters or fewer that is no word must join; an unknown token of four letters or more may stand. Of all readings, the one with the fewest unknown tokens wins ("rel ieve": "relieve", although "rel" is a dictionary word).
- **Ambiguity.** Where the readings with the most and the fewest words differ, the document decides: each reading scores the count of its rarest word in the document's clean text and unambiguous repairs, and the higher wins ("O pe rati ng": "Operating", not "Ope rating"). With no winner, a reading that makes the span one word of 6 letters or more wins ("fol lowi ng"). Otherwise the span is left as printed and reported `AMBIGUOUS` ("b e a t": beat, be at). Words printed whole ("a part") stay, unless the document uses the joined word more than the rarest printed one ("ope rate").
- **Unresolved.** A piece that fits no known word is left as printed together with the words joined next to it ("Pe te rb il t"), and reported `UNRESOLVED`; the rest of the clause is repaired. Adding the name as a project word fixes it at the next run.
- **Punctuation.** A lone "," or "." joins the word before it, a lone "(" the word after it.

Step 400 replaces the run's rows in `gata_run_spaced_clauses` (`V1_20__run_spaced_clauses.sql`) on every attempt: one row per clause repaired, ambiguous or unresolved, with the original, the stored text, the spans left as printed and the fragments. Its details carry `letterSpacing`: the dictionary, whether the document is letter-spaced, texts repaired, document words, and clauses per outcome.

| Endpoint | Does |
|---|---|
| `GET /api/v1/runs/{runId}/spaced-clauses?outcome=&limit=` | A run's clauses, in document order |
| `GET /api/v1/projects/{projectId}/spaced-clauses?outcome=&limit=` | Clauses of the project's active runs |
| `GET /api/v1/projects/{projectId}/spaced-fragments?limit=` | Pieces of unresolved clauses, most clauses first, with a sample: the list to turn into project words |
| `GET`, `PUT`, `DELETE /api/v1/projects/{projectId}/words[/{word}]` | The project's words, for the letter-spacing repair and the `SPELLED` rule |

Settings `gata.text-repair.letter-spacing.*`: `enabled` (true), `fragment-share` (0.25), `min-words` (8), `max-join` (10), `min-standalone` (4), `document-share` (0.3). Project words and a changed setting take effect at the next run of step 400.

## Split-word repair

### Vocabulary rules

`TextRepair` runs at the end of `StructureBuilder.build`, for documents that have line breaks: MinerU's reading of a PDF or an image. Authored files and MinerU's native reading of Word, HTML and slide files have none and are not repaired.

- **Candidates.** One hyphen between two runs of at least two letters, with at most one space after it (MinerU joins a line break with a space). Parts with digits, one-letter parts and hyphen chains are not candidates, so part numbers are never touched.
- **Decision per form.** All occurrences of a form are treated alike:

  | Rule | Decision | When |
  |---|---|---|
  | `VOCABULARY` | JOIN | The joined word appears in the document at least as often as the hyphenated form |
  | `HYPHENATED_MORE_COMMON` | KEEP | The joined word appears, but less often: the hyphen is the author's spelling |
  | `SPELLED` | JOIN | The joined word never appears, but the word test (spelling dictionary and project words) knows it and not both parts: "POSI-TION" printed once. Step 400 only; "pull-down" and "in-to" are two words and go to the rules below |
  | `RECURRING_COMPOUND` | KEEP | The joined word never appears and the form recurs 3 or more times |
  | `PREFIX` | UNDECIDED | The first part is a prefix (re, pre, non, co, de, un, anti, sub, self, ...): "re-cover" and "recover" are different words, so the vocabulary proves nothing |
  | `UNSEEN` | UNDECIDED | The form is rare and the joined word never appears |
  | `DECIDED` | JOIN or KEEP | The project has a stored decision for the form (below); applied ahead of every other rule |

- **What is repaired.** Prose, admonitions, list items, captions, footnotes, figure text, contents entries and section titles. Table cells count toward the vocabulary but are not changed, because a cell is a value, not running text. Code and equations are neither read nor changed.
- **What a repair does.** It removes the hyphen and the space after it. Letters never change.

Step 400 replaces the run's rows in `gata_run_split_words` (`V1_08__chunks.sql`) on every attempt: one row per form, with decision, rule, counts and element indexes, so a reviewer sees what was joined, kept and left open. Step 400's details carry the counts as `splitWords`.

### Model and reviewer decisions

A decision belongs to the project, not to a run: a form is judged once and every document of the project gets the same answer. Decisions are stored in `gata_split_word_decisions` (`V1_08__chunks.sql`): project, form key, JOIN or KEEP, source `MODEL` or `REVIEWER`, and the model and prompt version of a model decision.

- **Model.** `SplitWordJudge` asks the chat model about a batch of forms in one call. For each form it shows the form, its joined spelling, how often each is printed in the project, and a few sentences around it from the project's active chunks. The response schema allows exactly one `{id, broken}` per form, so the model writes no free text. An answer for an unknown id, a second answer for a form, or a form left out keeps that form open. A call cut off at its token limit is retried once with another seed. The prompt says to answer false when unsure, so a doubtful form stays hyphenated.
- **Reviewer.** A reviewer's decision replaces a model's and may overturn a vocabulary decision. Deleting it gives the form back to the rules.
- **Applying.** Step 400 loads the project's decisions and passes them to `TextRepair`. They take effect at the next run of step 400, for example `POST /api/v1/projects/{projectId}/refresh?fromStep=400&mode=STALE`.

| Endpoint | Does |
|---|---|
| `GET /api/v1/runs/{runId}/split-words?decision=` | A run's forms |
| `GET /api/v1/projects/{projectId}/split-words?decision=` | Forms over the project's active runs, with each form's decision and who made it |
| `POST /api/v1/projects/{projectId}/split-words/decide?limit=` | The model decides open forms (UNDECIDED in some active run, no stored decision), most printed first, up to `max-forms`; answers with the counts and how many remain. One request per project at a time. A model decision never replaces a stored one |
| `GET /api/v1/projects/{projectId}/split-word-decisions` | Stored decisions |
| `PUT …/split-word-decisions/{formKey}` `{"decision": "JOIN"\|"KEEP"}` | A reviewer's decision |
| `DELETE …/split-word-decisions/{formKey}` | Back to the rules |

Settings `gata.split-words.*`: `batch-size` (20), `max-tokens` (4096, reasoning included), `contexts` (3 sentences per form), `context-chars` (200), `max-forms` (500 per request).

## Cross-references

Step 400 finds the references in each chunk's text with `ReferenceFinder` and stores them in `gata_chunk_references` (`V1_08__chunks.sql`): chunk, kind, label, and the target within the document.

- **Tables and figures** by caption label ("Table 7-8", "Figure FO-45, Sheet 3"), resolved to the first table or figure with that label and sheet: its section (`target_section_no`, the same number as `gata_chunks.section_no`) and first element (`target_element_index`).
- **Sections** by number ("6-4.2", "B-3", "4.2.1"). A number is taken after a cue word (paragraph, para., section, see, refer to, per, perform, IAW, in accordance with), or when it has a dash and is a section number of the document, which also catches the second number of "paragraphs 6-4.2 and 6-4.3". A dotted number without a dash needs a cue. A number after "page" is a page label, a number inside a table or figure label belongs to the label, and a section's reference to itself is left out. Thread sizes ("10-32"), values ("2.3 mm"), part numbers and dates are not taken.
- **Documents** by identifiers shaped like the document's own printed id: for "SG818-SZ-MMM-030", any "SG818-SZ-MMM-" with three digits. Step 400 stores each run's printed id in `gata_ingestion_runs.printed_document_id`. The view `gata_chunk_reference_targets` resolves a document reference at read time to the one other document of the project whose active run prints that id, so a volume ingested later resolves without re-chunking. Two documents printing the same id leave it unresolved.
- A reference that does not resolve keeps its label with no target ("paragraph 7-1.3" of another volume).

| Endpoint | Does |
|---|---|
| `GET /api/v1/chunks/{chunkId}/references` | A chunk's references with their targets |
| `GET /api/v1/runs/{runId}/references?top=` | Counts per kind, resolved and not, with the labels most often left unresolved |

Step 400's details carry the counts as `references`.

## Section names

`SectionNamer` runs in `StructureBuilder.build` after the split-word repair. It names chapters and appendices whose heading is only the label ("APPENDIX K"), from these sources in order of trust:

1. **Contents.** A contents line for the same label and number in the front matter: contents entries, paragraphs and list items outside any chapter or appendix, so a bound-in manual's own contents is not read. Also a heading elsewhere with the same kind and number and a title, which is what MinerU makes of a contents line it read as a title. Leaders and page references are removed. A bare number after a single space is kept, because it can be part of a name ("ControlLogix 5580"). A label alone on its line takes the next line.
2. **Running header.** The page header printed most often on the section's pages, on at least 30% of them and at least 2 pages, that is neither the document id nor printed on more than half of all pages. Headers are compared without page numbers.

Sections ("SECTION II") are not named, because their numbers restart in every chapter. The heading becomes label plus name, so the name reaches every chunk's breadcrumb and vector. The `synthetic` flag still says whether MinerU delivered the heading. Each naming is a `SECTION_NAMED` diagnostic, shown by the extraction preview and listed in step 400's details as `sectionsNamed`.

## Section tree

Step 400 writes the run's section tree to `gata_sections` (`V1_08__chunks.sql`). `SectionRows` builds it from the same `StructuredDocument` the chunker used, one row per entry of `sections()`, so `section_no` is the number the chunks carry. An uploaded image gets the root row alone.

| Columns | Meaning |
|---|---|
| `parent_no` | Parent's number; NULL for the root, always lower than the section's own |
| `kind`, `number`, `title`, `heading`, `section_path`, `depth`, `synthetic` | The section as the structure layer built it |
| `chunks`, `first_ordinal`, `last_ordinal` | Chunks carrying the section's own number |
| `subtree_first_ordinal`, `subtree_last_ordinal` | The section and all its descendants, which the chunker emits as one run of ordinals |
| `first_page_idx`, `last_page_idx` | Pages of the section and its descendants |

A small leaf joined with its siblings has no chunks of its own: its text is in the parent's chunks, under its heading. The parent is a deferred foreign key within the run, and check constraints keep the ranges consistent.

| Endpoint | Does |
|---|---|
| `GET /api/v1/runs/{runId}/sections` | The tree |
| `GET /api/v1/chunks/{chunkId}/section` | A chunk's section and every section above it, root first |

A retrieval application expands a hit to its section by `first_ordinal`..`last_ordinal`, to its subsections by the subtree range, and to a parent the same way one level up. The release carries the table, so GATA-CHAT expands and cites the same way. Step 400's details carry the count as `sections`.

## Context lines

Step 500 (`context_lines`) writes one sentence per selected chunk that places it in its document ("Steps 8 to 14 of installing the PME on the LS4 platform") and puts it on its own line at the end of the chunk's header. The header is embedded and keyword-indexed with the text, so the line reaches the vector, the full-text index and step 600's question prompt. Lines are stored in `gata_chunk_contexts` (`V1_08__chunks.sql`).

- **Off by default.** It costs one chat call per chunk, so it is turned on for a deployment when the evaluation shows misses it would fix and no others getting worse. Turned off, step 500 removes the run's lines and restores the headers.
- **Prompt** (`ContextPrompt`). The base header (document line and heading path), the opening of the chunk's section when the chunk does not open it, and the chunk's text. The answer is one sentence of at most 40 words, using only what it was shown. A line is rejected when it is shorter than 20 or longer than 400 characters, or when it holds a number that is not in the header, the opening or the text, so a value the model invented never reaches the index.
- **Plan** (`ContextPlan`). A chunk not selected loses its line. A DONE line is kept unless a refresh says to redo it (STALE: another model or prompt version; ALL: written before the request). A FAILED line is tried again on every execution. The rest get a line.
- **Reuse.** A chunk whose base header and text (`base_sha256`) match a chunk of an earlier run of the document gets a copy of its line, unless the refresh is ALL. A re-run of an unchanged document therefore makes no chat calls, and its embedded text, vectors and questions stay the same.
- **Header.** The header becomes the base header plus the line, and `embed_sha256` and `token_count` are recomputed. A changed header deletes the chunk's CONTENT vectors, so step 700 embeds exactly the chunks whose line changed. A line that would take the chunk past the embedding model's input limit is stored as FAILED and the base header is kept; that is a limit of the chunk, not a failed call, so it leaves no failure record.
- **Errors.** A chat server that is down stops the step with Retry, stored lines stay, and the error names the chunk it was on. An unusable answer or a call that timed out is that chunk's FAILED line, the step goes on, and its failed calls are kept in `gata_llm_failures` under the chunk until a later line succeeds; `gata.llm.items.max-consecutive-timeouts` chunks in a row timing out stop the step with Retry instead. Step details: selected, kept, reused, generated, failed, timed out, too long, redone, removed, headers changed, lines, output tokens, model time.
- **Result.** The step reports every chunk as an item: lines DONE are OK, FAILED lines (too long ones included) failed, and chunks the settings leave out skipped. With failed lines the result is PARTIAL; context lines are optional, so the run goes on, and `onlyGaps=true` with mode FAILED redoes only those lines.

Settings `gata.context.*`: `enabled` (false), `kinds` (TEXT; table and figure chunks already carry a model-written description), `min-tokens` (40; a shorter chunk is mostly its heading), `max-tokens` (2048 per call, reasoning included), `max-concurrent-calls` (1, across all runs), `opening-chars` (600).

## Applying changes to documents already ingested

Every attempt of step 400 rewrites the run's chunks with new ids. A refresh of a run from step 400 therefore loses that run's questions (step 600) and context lines (step 500), and the model makes them again: hours per manual. Reuse looks only at earlier runs of the document.

To apply chunking changes to an ingested document, upload it again as a new run (`POST …/documents?incrementRun=true`). Its unchanged chunks reuse the earlier run's questions, context lines and vectors, and only changed chunks call a model. A refresh from step 500 or later keeps the chunks, so it keeps everything that is unchanged.

## Measuring

Changes to chunk text are measured with `POST /api/v1/search/evaluate` and `gata-in search evaluate` against a question set in `gata-intake/src/test/resources/retrieval-eval/`, with a `group` per kind of question (procedure, part number, fault, specification, vendor manual), and each report is saved with its date and chunker version.

## Open points

- **AWE evaluation set.** A set of at least 40 questions over the AWE manuals is still to be written. Until it is scored, whether to turn on context lines is undecided.
- **Appendix references as a naming source.** `ReferenceFinder` has no APPENDIX kind. With one, references such as "Appendix K, MVI56-DFCM User Manual" would become a third source for `SectionNamer`, after contents and running headers.
