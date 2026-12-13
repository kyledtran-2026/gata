# Chunk quality: work plan

Five weaknesses of the chunks step 30 produces, and the steps that fix them, in order. Each step ends with what must be true before the next starts. Steps 1 to 4 need no model except step 1b; step 5 is built only if the evaluation asks for it.

| # | Weakness | Effect on retrieval | Fix |
|---|---|---|---|
| 1 | Words split by a line-break hyphen ("STA-TOR") | The chunk's vector and keyword index miss the word | Rejoin them in the structure layer, decided from the document's vocabulary; a model decides what the vocabulary cannot |
| 2 | Cross-references ("perform 6-4.2", "see Table 7-8") are plain text | GATA-CHAT cannot fetch what a chunk points to | Store every reference of a chunk with its resolved target |
| 3 | Generic headings in bound-in vendor manuals ("Appendix K > Installation > Removal") | Their chunks compete with every other "Removal" | Name the sections from the contents pages, running headers, and incoming references |
| 4 | Sections exist only as a breadcrumb and a counter | GATA-CHAT cannot expand a hit to its whole procedure or its parent | Store the section tree |
| 5 | Chunks deep in a long procedure do not say what they are about | Weak vectors where headings are weak | A model-written context line per chunk, only if the evaluation shows misses of this kind after 1 and 3 |

## 0. Baseline

Every step below changes chunk text or adds data, so its effect is measured against the evaluation set.

- At least 40 questions over the AWE manuals, with a `group` per kind (procedure, part number, fault, specification, vendor manual), in `src/test/resources/retrieval-eval/`.
- `scripts/evaluate-search.ps1` run and the report saved with the date and chunker version.

Steps 1a, 2 and 4 do not depend on it; deciding step 5 does.

## 1. Split words

### 1a. Vocabulary repair (no model)

`TextRepair` runs at the end of `StructureBuilder.build`, so steps 25, 27 and 30 all see the same text, for documents with line breaks (MinerU's reading of a PDF or an image).

- Candidates: one hyphen between two runs of at least two letters, with at most one space after it. Parts with digits, one-letter parts and hyphen chains are not candidates.
- Per form: JOIN when the joined word appears in the document at least as often as the hyphenated form; KEEP when the joined word appears less often (the author's spelling) or never appears and the form recurs 3 or more times (a compound); UNDECIDED when the first part is a prefix (re, pre, non, co, ...) or the form is rare and the joined word never appears.
- Repaired: prose, admonitions, list items, captions, footnotes, figure text, contents entries, section titles. Table cells count toward the vocabulary but are not changed; code and equations are untouched.
- Only a hyphen and the space after it are removed; letters never change.
- `V1_24__split-words.sql`: `gata_run_split_words`, one row per form per run with decision, rule, counts and element indexes. Step 30 replaces the run's rows on every attempt and reports the counts in its details.
- `GET /api/v1/runs/{runId}/split-words` and `GET /api/v1/projects/{projectId}/split-words` (over the documents' active runs), both with `?decision=`.
- `Chunker.VERSION` becomes 2.

**Done when** the AWE volumes are refreshed from step 30, the project list of JOIN forms has been read through without a wrong join, and the evaluation scores are no worse.

### 1b. Model decisions

For the forms a project's documents left UNDECIDED. A decision belongs to the project, not to a run: a form is judged once and every document gets the same answer.

- `V1_25__split-word-decisions.sql`: `gata_split_word_decisions` (project, form key, JOIN or KEEP, source `MODEL` or `REVIEWER`, model and prompt version for a model decision, decided at), and rule `DECIDED` allowed in `gata_run_split_words`.
- `SplitWordJudge` asks the chat model about a batch of forms (`gata.split-words.batch-size`, 20) in one call. Per form it shows the form, its joined spelling, how often each is printed in the project, and up to three sentences around it from the project's active chunks. The schema allows exactly one `{id, broken}` per form; the model writes no text. An answer for an unknown id, a second answer for a form, or a form left out keeps that form open. A cut-off answer is retried once with another seed. The prompt says to answer false when unsure.
- `POST /api/v1/projects/{projectId}/split-words/decide?limit=` decides open forms (UNDECIDED in some active run, no decision yet), most printed first, up to `gata.split-words.max-forms`, and answers with the counts and the forms `remaining`. One request per project at a time. A model decision never replaces a stored one.
- `GET /api/v1/projects/{projectId}/split-word-decisions`; `PUT .../split-word-decisions/{formKey}` with `{"decision": "JOIN"|"KEEP"}` for a reviewer, which replaces a model's decision and may overturn a vocabulary decision; `DELETE` gives the form back to the rules. `GET .../split-words` shows each form's decision and who made it.
- Step 30 loads the project's decisions and passes them to `TextRepair`, which applies them ahead of its rules (rule `DECIDED`). They take effect at the next run of step 30, such as `POST /api/v1/projects/{projectId}/refresh?fromStep=30&mode=STALE`.

**Done when** a refresh from step 30 leaves no UNDECIDED form that occurs more than once, and a sample of 50 model decisions has been checked by hand.

## 2. Cross-references

Step 30 finds the references in each chunk's text with `ReferenceFinder` and stores them in `gata_chunk_references` (`V1_26__chunk-references.sql`): chunk, kind, label, and the target within the document.

- **Tables and figures** by caption label ("Table 7-8", "Figure FO-45, Sheet 3"), resolved to the first table or figure with that label and sheet: its section (`target_section_no`, as `gata_chunks.section_no`) and first element (`target_element_index`).
- **Sections** by number ("6-4.2", "B-3", "4.2.1"). A number is taken after a cue word (paragraph, para., section, see, refer to, per, perform, IAW, in accordance with), or when it has a dash and is a section number of the document, which also catches the second number of "paragraphs 6-4.2 and 6-4.3". A dotted number without a dash needs a cue, a number after "page" is a page label, a number inside a table or figure label is the label's, and a section's reference to itself is left out. Thread sizes ("10-32"), values ("2.3 mm"), part numbers, and dates are not taken.
- **Documents** by identifiers shaped like the document's own printed id: for "SG818-SZ-MMM-030", any "SG818-SZ-MMM-" with three digits. Step 30 stores each run's printed id (`gata_ingestion_runs.printed_document_id`), and the view `gata_chunk_reference_targets` resolves a document reference at read time to the one other document of the project whose active run prints it, so a volume ingested later resolves without re-chunking. Two documents printing the same id leave it unresolved.
- A reference that does not resolve keeps its label with no target ("paragraph 7-1.3" of another volume).
- `GET /api/v1/chunks/{chunkId}/references` lists a chunk's references with their targets; `GET /api/v1/runs/{runId}/references?top=` counts them per kind, resolved and not, with the labels most often left unresolved. Step 30's details carry the counts as `references`.

**Done when** a sample of 50 references in one AWE volume resolves correctly or is correctly left unresolved.

## 3. Names for bound-in manuals

`SectionNamer` runs in `StructureBuilder.build` after the split-word repair, so every step sees the same names. It names chapters and appendices whose heading is only the label ("APPENDIX K"), from, in order of trust:

1. **Contents.** A contents line for the same label and number in the front matter (contents entries, paragraphs, and list items outside any chapter or appendix, so a bound-in manual's own contents is not read), or a heading elsewhere with the same kind and number and a title, which is what MinerU makes of a contents line it read as a title. Leaders and page references are removed; a bare number after a single space is kept, because it can be part of a name ("ControlLogix 5580"). A label alone on its line takes the next line.
2. **Running header.** The page header most printed on the section's pages, on at least 30% of them and at least 2 pages, that is neither the document id nor printed on more than half of all pages. Headers are counted without page numbers and named as printed when every page prints the same text.
3. **Incoming references** naming the appendix ("Appendix K, MVI56-DFCM User Manual"). `ReferenceFinder` does not yet take appendix references; adding an APPENDIX kind gives this source.

Sections ("SECTION II") are not named, because their numbers restart in every chapter. The heading becomes the label and the name, so it reaches every chunk's breadcrumb and vector; the `synthetic` flag still says whether MinerU delivered the heading. Each naming is a `SECTION_NAMED` diagnostic, shown by the extraction preview and listed in step 30's details as `sectionsNamed`.

**Done when** every appendix of -070 and -080 has a name, and the vendor-manual group of the evaluation is no worse.

## 4. Section tree

- `gata_sections` (run, section number as `section_no`, parent `section_no`, kind, printed number, title, depth, synthetic, first and last chunk ordinal, first and last page), written by step 30.
- The release carries it, so GATA-CHAT can expand a hit to its section or parent and cite it.

**Done when** every chunk's `section_no` has a row and parents form a tree.

## 5. Context lines (conditional)

A one-sentence, model-written line per chunk placing it in its procedure ("Steps 8-14 of removing the PME hinge assembly, LS4 platform"), embedded between the header and the text. Built only if, after steps 1 and 3, the evaluation shows misses where the right chunk does not say what it is about. It is a pipeline step with its own prompt version, so a refresh re-embeds only chunks whose line changed.
