# Project language: plan

A project holds documents in one language. Text in another language (the French and Spanish sections of Peterbilt Trucks' bilingual manuals) is dropped before chunking: it doubles the model work of steps 300 to 700 and puts French chunks into English search. The letter-spacing repair, whose dictionary is English, then never sees it either.

## Decisions

| Topic | Decision | Reason |
|---|---|---|
| Setting | One language per project, `gata_project_ingestion_settings.language`, an ISO 639-1 code | A project serves one audience; a customer that needs two languages gets two projects |
| Default | English: a project without a row, or a row without a language, is English | Every project so far is English; bilingual manuals lose their other sections at their next run |
| What is dropped | Text units (prose, admonitions, list items, contents entries) detected as another language, sections left empty by that, and tables whose caption and cells are another language. Figures stay; a figure caption in another language is cleared | Figures are described by the vision model in the project's language, so the picture is still useful; a French caption would only add French words to the chunk |
| What is kept | Text too short to tell (part numbers, "PACCAR", units, fewer than `min-letters` letters), text with a part in the project's language ("Steer Axle / Essieu directeur - Operator's Manual"), and text where the project's language scores within `min-gap` of the best one | Dropping needs evidence; a doubt keeps the text |
| Detection | Lingua, restricted to the supported languages, per text unit | Most units are one sentence or less. Lingua was measured on such text (stage 2); Apache describes OpenNLP's model as working well from two sentences up |
| The rule | The gap between the best language and the project's language, not a minimum score | Lingua's scores are relative: the best language always has 1.0, even for a list of part numbers |
| Where | `LanguageFilter` in `StructureBuilder.build`, after the tree is built and before the text repairs; steps 310, 320 and 400 pass the filter of the run's language (`LanguageFilterSource.forRun`) | Tables, chunks and their sections come from one filtered structure; the repairs see only the project's language |
| Recorded on the run | `gata_ingestion_runs.language`, copied when the run is created and by a refresh from step 400 or earlier; a refresh from a later step keeps the run's | A setting changed during a run does not change it halfway, as with `hold_after_step`. After step 400 the chunks stay, so the run must keep saying which language they were made for |
| A document all in another language | The required step `check_language` (215), after parsing and before step 300, fails with "Document is fr, project is en" (stage 5). Step 400 keeps the same check for runs that do not pass through 215 | A French manual uploaded to an English project is a mistake to show, not an empty document to complete, and it is shown before the model steps spend time on it |
| Reporting | Step 400's details `language`: project language; texts, tables and letters dropped per detected language; captions cut; how many sections were dropped, with the first 20 headings | A reviewer sees what was left out. The extraction preview builds without a run, so it shows the whole document |
| Letter-spacing repair | Runs only when the project language is English; `LetterSpacing.otherLanguage` stays as a second guard | The dictionary is English |

## Stage 1: the setting

**1a: schema, enum, runs (done).** Changes no text, chunk or answer.

- `V1_22__project_language.sql`: `gata_project_ingestion_settings.language` and `gata_ingestion_runs.language`, `VARCHAR(5)`. NULL is English for the setting; on a run, NULL means the run is older than the column. CHECK lists the supported codes; comments. Runs twice.
- `ProjectLanguage` (`extraction.language`): `@Catalogued` `CodedValue` (`projectLanguage`), codes `en`, `fr`, `es`, `de`, `it`, `pt`, claiming both columns. JSON writes the code and reads it in any case; anything else is refused with the supported codes.
- `IngestionSettingsRepository.language` and `saveLanguage`, apart from the `Settings` record: `save` writes that record whole, so a caller replacing the candidates (applying a learning session) cannot reset the language.
- Runs copy it at creation and refresh (`IngestionRepository.insertRun`, `RunRefreshRepository.request`).
- Tests: `ProjectLanguageTest` (codes against V1_22's checks, parsing, JSON); `RunLanguageTest` (integration: no settings row, a row without a language, a run keeping its language, hold and language saved apart, refresh from step 400 and from step 600).
- Checked here: `ProjectLanguage` compiled against stand-ins; the migration run twice and the insert, refresh and setting statements run on Postgres 16 against reduced tables. Not run here: Maven, Spring, Jackson.
- Done when `mvn test -pl gata-intake -am -Dtest="ProjectLanguageTest,EnumCatalogTest"` and `mvn test -pl gata-intake -am -Pintegration -Dtest=RunLanguageTest` pass and startup logs the coded values matching their checks.

**1b: the API (built from the working tree's files; build on Windows pending).**

- `GET`/`PUT /projects/{projectId}/ingestion-settings` carry `language`; a PUT without it, or with null, keeps the current value. Allowed while a learning session is open, as candidates are.
- `ProjectLanguageSettingTest`: GET answers the code; the PUT changing and keeping it; an unknown code answering 400 with nothing saved; an open learning session.
- Checked here: the service compiled and its update rules run against stand-ins. The test itself (MockMvc, Mockito, Jackson) was not run here.
- Done when `mvn test -pl gata-intake -am` passes.

## Stage 2: detection (done)

| File | Content |
|---|---|
| `pom.xml` (parent and `gata-intake`) | `com.github.pemistahl:lingua` 1.2.2, version in the parent's properties. Lingua with its dependencies (Kotlin, Moshi, fastutil) is about 110 MB |
| `LanguageDetection` (`extraction.language`) | `otherLanguage(text, project)`: the other language, or null to keep the text. `scores(text)` for tuning. Free of Spring; one instance for all threads; models loaded at creation (1.4 s, about 160 MB of heap) |
| `LanguageProperties`, `application.yaml` | `gata.language.*`: `min-letters` (30), `min-gap` (0.10), `part-min-letters` (15), checked at startup |
| `LanguageConfig` | Creates the bean |
| `LanguageDetectionTest` | French and Spanish found; the project's language kept; an English text in a French project; letter-spaced English kept; part numbers, names, short and mixed text kept; many threads |

Measured with the real detector and these settings, on texts of 30 letters or more in an English project:

| Text | Dropped |
|---|---|
| Manual-style French (20) and Spanish (15) units | all |
| Manual-style English units (20); part-number, name and mixed lists (9) | none |
| News sentences, English (934) | none |
| News sentences, French, Spanish, German, Italian, Portuguese (933 to 958 each) | 96 to 99% |
| First seven words of those sentences, English / the others | none / 93 to 98% |
| English with spaces inserted at 35% / 70% of letter pairs (1,000 each) | none / 0.9% |
| An English sentence followed by one / two French ones in one text (20 each) | 5% / 25% |

- The news sentences are Lingua's own test set, not its training data; the manual-style texts were written for this test. The steer axle manual itself is checked in stage 3.
- Mixed texts are lost only where an English heading runs into French without punctuation or a slash.
- Between close languages the name can be wrong (a short Spanish phrase as Portuguese). The text is dropped correctly; the per-language counts of step 400 can be off by such cases.
- Checked here: the classes compiled and all nine tests passing against the real Lingua 1.2.2 jar on Java 21, with stand-ins for Spring, JUnit and AssertJ. Not run here: Maven, Spring, Java 25.
- Done when `mvn test -pl gata-intake -am -Dtest="LanguageDetectionTest,ProjectLanguageTest"` passes and the startup log shows the languages loaded.

## Stage 3: the filter

**3a: the filter (done).**

| File | Content |
|---|---|
| `LanguageFilter` (`extraction.structure`) | `apply(root)` returns the filtered tree and a `Summary`; `NONE` leaves everything in. Asks a `Judge`, so it knows neither the detector nor the database |
| `LanguageFilterSource` (`extraction.language`) | `forRun(runId)`: the filter for the language recorded on the run, English when none is |
| `LanguageDetection` | Gains `otherOverall` (by the text as a whole, for tables) and `isIn` |
| `LanguageFilterTest` | With the real detector, on a tree like the steer axle manual's |

- A list or contents page is judged whole, then line by line. Texts too short to judge alone are judged together when their section lost text and has no longer text in the project's language.
- A table goes when caption, cells and footnote together are in another language. It stays when its caption, a column, or a quarter of its rows read as the project's language, so bilingual tables keep both halves.
- A figure's caption is cut to its label ("Figure 3"), so references to it still resolve. A French section with figures stays, with its title and the figures.
- `Summary.documentInOtherLanguage()`: text was dropped, nothing that stayed reads as the project's language, and what stayed is less than what went.
- Checked here: compiled with `-Xlint:all` against stand-ins with the project's signatures; the nine tests pass with the real Lingua jar.

**3b: the wiring (done; the re-run below confirms it on real data).**

- `StructureBuilder`: a `build` with a `LanguageFilter`; the filter before the repairs; the letter-spacing repair only for an English project.
- `StructuredDocument`: a last component `language` (`LanguageFilter.Summary`); the constructor without it stays.
- `TableReextractionStepHandler`, `TableExtractionStepHandler`, `ChunkingStepHandler`: take `LanguageFilterSource` and pass `forRun(ctx.runId())`. Step 400 fails for a document in another language and adds `language` to its details.
- Done when the steer axle manual, run again, has no French TEXT chunks (`other-language-chunks.sql` does not list it) and step 400's `language` names the French sections.


## Stage 4: documentation (done)

- `claude/chunk-quality.md`: the part "Project language": detection, what is left out, reporting, settings.
- `claude/dev-runbook.md`: setting the language (section 5), what a run left out (section 7), `Document is fr, project is en` (section 13).
- `claude/enums.md`: `projectLanguage`. `claude/key-management-plan.md` needs no change: there is no new endpoint.

## Stage 5: the check before the model steps (built; build and tests on Windows pending)

A document in the wrong project fails right after parsing, before steps 300 to 320 and before it takes a slot in the `llm` lane.

| Topic | Decision | Reason |
|---|---|---|
| A step of its own | `check_language` (215), phase PARSING, no service | Steps 300 to 320 are optional for a PDF, so a failure in one is recorded as skipped and the run goes on. In the parsing steps, a retry after correcting the language would parse the document again |
| Required | In no type's `optional_steps` | A failure must stop the run |
| Types | Every type with a parsing step; not uploaded images | An image has no text before step 300 describes it |
| Position | After `parse_authored` (210) | It follows either parser and the text re-read (205). A learning session's hold at 210 stays as it is; its documents are checked when they are released |
| Verdict | The structure and language filter of steps 310 to 400, and `Summary.documentInOtherLanguage()` | The same input and rules give the same answer as step 400 |
| Stored | Nothing; the details carry `language`, as step 400's do | The first step that stores tables or chunks records the profile |
| After correcting the project's language | `POST /runs/{runId}/refresh?fromStep=check_language`: `RunRefreshService.FIRST_AFTER_PARSING` is this step | The refresh takes the new language and does not parse again. A retrigger keeps the run's old language and fails again |

| File | Content |
|---|---|
| `Step` | `CHECK_LANGUAGE(215, "check_language", PARSING, no service)` |
| `V1_28__check_language_step.sql` | The catalog row and the step lists with 215; `optional_steps` untouched. Runs twice |
| `LanguageCheckStepHandler` (`extraction.language`) | The check. A missing or unreadable content list: Fail; an object store error: Retry |
| `RunRefreshService` | A refresh may start at 215 |
| `LanguageCheckStepHandlerTest`, `RefreshFromLanguageCheckTest`, `StepTest` | The verdicts with the real detector; the refresh; the catalog and every step list against V1_28 |

- Checked here: the handler compiled with the project's structure, language, resolver and step classes (Java 21, `-Xlint:all`) and run with a stand-in detector: French in an English and a French project, a bilingual document, part numbers only, no content list, a store error; V1_28 run twice on Postgres 16 with the seed and V1_19; `StepTest`'s catalog and step-list rules run. Not run here: Maven, Spring, Mockito, Lingua.
- Runs keep the step list they were created with, so runs already under way are checked at step 400.
- Done when `mvn test -pl gata-intake -am` passes, startup logs `Step catalog matches the Step enum: 13 steps`, and a French manual uploaded to an English project is FAILED at 215 with no attempt at step 300.

## Applying to documents already ingested

A new run (`incrementRun=true`) drops the other-language sections; their chunks, questions and vectors go with the old run.

`claude/scripts/other-language-chunks.sql` lists the documents with French or Spanish TEXT chunks. Only those change when the filter is in; the letter-spacing numbers of the others stay comparable.

## Open points

- **Refresh from step 400 after a language change.** The run takes the new language, but its tables were read by steps 310 and 320 in the old one. The runbook says to refresh from `check_language` (215) instead, which reads the tables again. The same rule as for the extraction profile (take the new value only when no structure step comes before the refresh) would close it in code.
- **Lingua's size.** The jar holds the models of 75 languages; the six used take about 9 MB of its 80. If the image size matters (tablet), the unused models can be left out of the package.
- **License review.** Lingua is under Apache 2.0. Its models are statistics of the Leipzig corpora, whose downloads are offered under CC BY. For the same reviewer as the spelling dictionary.
- **Maintenance.** Lingua's last release is from 2022. `LanguageDetection` is the only class that knows it.
- **Question language.** Step 600 writes questions in English whatever the project language; a French project would need the prompt in French.
