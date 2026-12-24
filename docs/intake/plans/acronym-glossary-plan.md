# Acronym glossary: plan

Technical manuals define their abbreviations once ("Diesel Particulate Filter (DPF)") and then use the short form. A person asks about the "DPF", and a chunk that says only "Diesel Particulate Filter" is not found by keyword search, which requires every word of the question (`QueryCodes`). A glossary of each project's acronyms, harvested from its own documents, lets search match either form and gives GATA-CHAT the expansions.

Stage 1 harvests at step 400, so ingested documents need a new run to fill it. The later stages use the glossary and need no run.

## Decisions

| Topic | Decision | Reason |
|---|---|---|
| Source | The document's own definitions: in-text pairs and two-column abbreviation tables | Expansions differ between makers ("ESC" is Electronic Stability Control here, something else elsewhere); a general list would be wrong as often as right |
| In-text pairs | Schwartz and Hearst's frame: a short form of 2 to 10 characters in parentheses (two letters or more, a capital, no space; not a unit, a roman numeral, a capitalized word or a label like "A1") after its long form, or the reverse ("DPF (Diesel Particulate Filter)"), the long form looked for among at most `min(|A| + 5, 2·|A|)` words before the parenthesis. The match is stricter than theirs: every letter of the short form starts a word of the long form, with only small words ("of", "and") and second parts of compounds ("Anti-lock") between them; a word starts at a space, a hyphen or a slash ("Power Take-off", PTO) | Their letter-anywhere match accepts "Apply the brakes (ABS)"; abbreviations in manuals are built from word initials. On the conventional operators manual: 33 terms from 73 definitions, no wrong pair |
| Tables | A table of two columns whose first column holds short forms by the same shape test in at least 80% of its rows, or whose header names abbreviations ("Abbreviation", "Acronym", "Term") | Manuals often print an abbreviation list; its rows are definitions without parentheses |
| Text read | The repaired text (after the letter-spacing repair and `TextRepair`), of the units the repairs read; table cells for tables | Spaced text yields "( D P F )" and broken long forms |
| Not harvested | Short forms that are units (`LetterSpacing.UNITS`), roman numerals, a single letter, figure and step labels ("(A)", "(3)") | They are not abbreviations |
| Several expansions | Kept, each with its count; long forms are compared in lower case with no space around a hyphen ("Anti -Lock" and "anti-lock" agree); the project view orders by count | A document may define "ABS" twice in different wording ("Antilock Brake System", "Anti-lock Braking System"); a reviewer or the uses pick the most common |
| Storage | Per run, replaced on every attempt of step 400, as spaced clauses are; the project's glossary is a query over active runs | A re-run of one document never leaves its old terms behind |
| Review | Read-only in stage 1 | Wrong pairs are rare with the rule; a reviewer's override table can follow when the uses show a need |
| Table access | `JdbcClient` | Ingestion table |

## Stage 1: harvest at step 400 (built; build and tests on Windows pending)

| File | Content |
|---|---|
| `AcronymHarvester` (`extraction.structure`) | Pure. `harvest(root)`: the document's terms, each `Term(shortForm, longForm, source, occurrences, firstElementIndex)`; `definitions(root)` for each definition; `Source` TEXT or TABLE (`@Catalogued termSource`) |
| `ChunkingStepHandler` | Harvests from the built document's root (after the repairs and the language filter), replaces the run's terms; details `terms` (pairs, short forms, from tables). An edit by hand, listed in `STAGE8-CHANGES.md` |
| `V1_23__spacing_decisions_and_terms.sql` | `gata_run_terms`: run, short form, long form, long-form key, source, occurrences, first element index; primary key (run, short form, long-form key). Comments; runs twice |
| `RunTermRepository`, `TermController` (`chunking`) | `GET /api/v1/runs/{runId}/terms`, `GET /api/v1/projects/{projectId}/terms?q=&limit=` (short form, long form as most often printed, definitions, documents). READ. Rows in `claude/key-management-plan.md` |
| Tests | `AcronymHarvesterTest` (long form before and after; "Apply the brakes (ABS)" and "(if equipped)" refused; units, letters, numerals and capitalized words refused; the sentence boundary; an abbreviation table and a table of values; a document's terms counted), `SpacingDecisionMigrationTest`, `TermAccessTest` |

- The harvest runs in step 400 rather than in `StructureBuilder`, so `StructuredDocument` keeps its components.
- Done when the four letter-spaced manuals, run again, list DPF, DEF, SCR, ESC, ABS and ATC with their expansions, and a sample of 30 pairs checked by hand has no wrong pair.

## Stage 2: search (no re-run)

- Keyword search: a query's short forms (by `QueryCodes` and the project's glossary) also match their long forms as phrases, and a long form also matches its short form. Vector search unchanged.
- The evaluation reports the questions whose rank changed by the expansion.
- Done when `gata-in search evaluate` on a sample with acronym questions scores higher at keyword and hybrid, and no lower elsewhere.

## Stage 3: release and GATA-CHAT (no re-run)

- The release carries the project's glossary (`terms.ndjson`), so GATA-CHAT expands queries the same way and can show the expansion beside an answer.
- Release-format change, written into `release-format.md` with a format version step.

## Open points

- **Reviewer overrides.** A table of accepted and rejected pairs, if the harvest shows wrong pairs.
- **Acronyms never defined.** Short forms used but never expanded in the project are listed by stage 1's query as gaps; a model could propose expansions, reviewed before use.
