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

For the UNDECIDED forms of a project.

- `gata_split_word_decisions` (project, form key, decision, source `MODEL` or `REVIEWER`, model, prompt version, decided at). One decision per form per project, shared by every document of the project.
- A judge asks the chat model one structured question per form: the form, its joined spelling, how often each appears in the project, and up to three sentences where it occurs. The answer is `{"broken": true|false}`; the model returns no text. Forms are sent in batches; each form is asked once per project.
- `TextRepair` takes the project's decisions as overrides, ahead of its own rules (rule `DECIDED`). A REVIEWER decision wins over a MODEL one.
- `PUT /api/v1/projects/{projectId}/split-words/{formKey}` for a reviewer's decision; a refresh from step 30 applies decisions to existing runs.
- Where it runs: a project-level action (`POST /api/v1/projects/{projectId}/split-words/decide`), not a pipeline step, because a decision belongs to the project's vocabulary, not to one run.

**Done when** a refresh from step 30 leaves no UNDECIDED form that occurs more than once, and a sample of 50 model decisions has been checked by hand.

## 2. Cross-references

- `gata_chunk_references` (chunk, kind SECTION/TABLE/FIGURE/DOCUMENT, label as printed, target document, target section number), written by step 30 with the chunks.
- Labels found by patterns built from the extraction profile: its numbered-heading patterns for sections ("paragraph 6-4.2", "6-4.2"), `Caption`'s label pattern for tables and figures, and document identifiers in the form of the documents' own ids.
- Resolution: within the document first, then within documents of the project that the reference names. An ambiguous or unknown label stays unresolved (NULL target), and is resolved again when step 30 runs for another document of the project or when a release is built.

**Done when** a sample of 50 references in one AWE volume resolves correctly or is correctly left unresolved.

## 3. Names for bound-in manuals

In order of trust:

1. The volume's contents pages (`Navigation` units): "APPENDIX K ... MVI56-DFCM User Manual" names appendix K, including an appendix opened from page labels.
2. The running header inside the appendix, when one header dominates its pages and differs from the document id.
3. Incoming references from step 2 that name the appendix.

The name goes into the section title, so it reaches every chunk's breadcrumb and vector. Diagnostics record which source named each section.

**Done when** every appendix of -070 and -080 has a name from one of the three sources, and the vendor-manual group of the evaluation is no worse.

## 4. Section tree

- `gata_sections` (run, section number as `section_no`, parent `section_no`, kind, printed number, title, depth, synthetic, first and last chunk ordinal, first and last page), written by step 30.
- The release carries it, so GATA-CHAT can expand a hit to its section or parent and cite it.

**Done when** every chunk's `section_no` has a row and parents form a tree.

## 5. Context lines (conditional)

A one-sentence, model-written line per chunk placing it in its procedure ("Steps 8-14 of removing the PME hinge assembly, LS4 platform"), embedded between the header and the text. Built only if, after steps 1 and 3, the evaluation shows misses where the right chunk does not say what it is about. It is a pipeline step with its own prompt version, so a refresh re-embeds only chunks whose line changed.
