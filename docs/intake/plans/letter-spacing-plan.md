# Letter-spaced text: plan

Some PDFs place glyphs one by one, and the extractor's word-gap guess puts spaces inside words. MinerU's reading of the Peterbilt Trucks operator's manual (`1637662017_conventional_operators_manual_2017.pdf`, page 4-6) reads:

```
I n cold weathe r, fast e ng i n e sta rti ng hel ps rel ieve the loads on the el ectri ca l syste m
```

The chunk is stored that way. Full-text search indexes `sta`, `rti`, `ng`, so "starting" never matches; the content vector is computed from noise; GATA-CHAT would show the text and give it to the answering model. The chunk was found only through a step 600 question, which the model wrote cleanly.

**Status: closed.** Stages 0 to 3, 4a, 5 to 9 and 8b/8c are built and in production. The four letter-spaced manuals went from 156 to 29 unresolved clauses (bundled re-run results below). Stage 4b (OCR) is deferred. Stage 10's remaining docs and the open points at the end stay open for later.

This plan measures how much of the corpus is affected, then takes the text of each MinerU block from the best of three readings: MinerU's, PDFBox's reading of the PDF's text layer inside the block's box, and an OCR parse where the text layer fails. MinerU keeps the layout (blocks, boxes, reading order, tables, figures). A spell-checker word test repairs what no reading gets right, settles more hyphen splits, and reports (without changing) OCR-garbled text.

## Decisions

| Topic | Decision | Reason |
|---|---|---|
| Source first | Confirm on MinerU's `content_list.json` that the spaces are in MinerU's output; GATA adds none (`RichText` adds a space only beside inline formulas) | Repairing in GATA what a different `ocr_mode` avoids is the wrong fix |
| OCR override | Per document: `ocrMode` and `tier`, each null meaning the configured `gata.mineru.parse-options` value; read at every submission and recorded on the run before it | One bad text layer should not move every document to OCR. The run records what parsed it, so a comparison between runs is traceable |
| Text source | MinerU decides layout; the text of a block comes from PDFBox's reading of the source PDF inside the block's box when that reading has the same letters as MinerU's, else from OCR or MinerU by the table in stage 4 | Stage 0: a viewer copies the conventional manual cleanly, so its text layer has the right characters and only MinerU's word breaks are wrong. PDFBox reads the same characters and places breaks from glyph positions |
| Same-letters rule | PDFBox's text replaces MinerU's only when both are equal with whitespace removed (after `StringCleaner.clean`); anything else is a disagreement, decided by the ensemble or reported | Both read the same text layer, so equal letters mean only the spacing changes: the swap cannot introduce a wrong character, value or part number |
| Ensemble | OCR (a second MinerU parse with `ocrMode` OCR, stage 1) only for documents whose blocks stay letter-spaced or disagree after the PDFBox reading | OCR doubles parsing time and misreads small print and values; the text layer is exact where it is readable |
| Where the re-read lives | A parsing step `reread_text` (205) writes a replacement per element index under the run's prefix; `ContentLists` applies it when loading, so steps 300 to 400 read corrected text with unchanged element indexes | MinerU's output stays as delivered, for comparison and audit; no step needs to know where a block's text came from. Id 205, below `parse_authored` (210): a run held at the last parsing step, as learning sessions hold, has its text read again before anyone previews it |
| When PDFBox replaces | Same letters (`SPACING`), a paragraph, title or page-furniture block, and no more word pieces than MinerU's (`fragments`: tokens of one or two letters that are not a short word). On a tie the text layer's breaks are taken | Never splits a word MinerU kept whole; on a tie (page labels "3 -4 1", spaces before punctuation, words MinerU ran together) the viewer-like breaks win |
| Repair operation | Spaces are removed, never added; letters never change | Every true word break is among the spaces present, so the right reading is reachable. A name cannot become a different word; the only possible error is a wrong boundary |
| Word test | Membership only: Hunspell `spell()` through Lucene's pure-Java `Hunspell` (`lucene-analysis-common`), plus the document's clean words and the project's words | Affix rules recognize inflected forms without a huge list. `spell()` checks capitalization as written ("Paris" passes, "paris" does not). No frequencies: they add tuning without a gain here |
| Library | Lucene `lucene-analysis-common` (Apache 2.0), not LanguageTool (LGPL 2.1, pulls the whole English grammar module for one lookup) or JSymSpell (MIT, built for suggestions; a membership test on it is a hash set, and its frequency list mixes in Google Ngram data) | Permissive license, pure Java, thread-safe, affix-aware membership; the smallest dependency that does the job |
| Word data | The en_US Hunspell files generated from SCOWL (release 2026.02.25, size 60), `en_US.aff`/`en_US.dic` under classpath `dictionaries/`, overridable by `gata.spelling.dictionary`. The upstream `README_en_US.txt` (SCOWL permission notice, Ispell BSD license) sits beside them and ships in the jar; Lucene's jars carry their own `LICENSE` and `NOTICE` | SCOWL is under an MIT-like license and the affix file under BSD, so both can ship in a commercial package with their notices. Offline and in the package, so GovCloud and on-prem behave alike. Not the 2004 en_US files, which are LGPL |
| Short entries | One- and two-letter words count only when in the fixed short-word list (a, I, am, an, as, at, be, by, do, go, he, if, in, is, it, me, my, no, of, on, or, so, to, up, us, we) | The dictionary lists every single letter and short entries such as "ca", "ti", "co": exactly the fragments being repaired |
| Dictionary gaps | Technical terms and names the dictionary lacks ("stator", "Peterbilt") come from the document's clean words or the project's words | Checked on the release: "stator" is not in it, so the general dictionary alone does not cover a technical corpus |
| Document words | Words of the document's fragment-free texts that the word test does not know, of 5 letters or more, seen at least twice, compared without case | Names printed cleanly somewhere (title page, running header) join where they are spaced. Known words need no help; shorter unknown pieces ("stan dard", "WARN ING") are as often fragments of a spaced heading as words |
| Gate | A text is repaired when at least 25% of its words (and at least 8 words) are fragments: 1 to 3 letters and not known to the word test. In a letter-spaced document (30% of its texts of 8 words or more are), every text with a fragment is repaired | Clean text is never touched; headings and short list items of a spaced manual are repaired too |
| Standalone tokens | An unknown token of 4 or more letters may stay as it is; tokens with digits, slashes or markup stand alone and never join. A single hyphen inside a word is allowed ("a nti-lock" joins as "anti-lock"; known when known whole or every part is) | A long unknown token is a name or term, not a fragment; part numbers stay as printed |
| Unread pieces | Per clause (tokens up to one ending in `.,;:!?`): a fragment that fits no known word is left as printed together with the words joined next to it, the rest of the clause is repaired, reported `UNRESOLVED` | Words joined around a piece that fits nowhere are a guess ("Pete rb il t"); the rest of the clause is not |
| Unknown tokens count | Among valid readings, the ones with the fewest unknown standalone tokens are kept before the ambiguity check | Three-letter fragments can be dictionary words ("rel", "STA", "gin", "ow"), so "rel ieve" is a valid reading with "ieve" as an unknown standalone token; "relieve" has none and wins. Without this rule every such clause would be ambiguous |
| Ambiguity | The clause is read with the most and with the fewest words. Where they differ, the document's vocabulary (word counts of its clean text and unambiguous repairs) decides by each reading's rarest word; with no winner, one word of 6 letters or more wins; otherwise the span is left as printed, reported `AMBIGUOUS`. Words printed whole ("a part") stay unless the joined word is used more than the rarest printed one ("ope rate") | On the conventional manual, membership alone left 965 clauses ambiguous ("O pe rati ng": "Ope rating" or "Operating"); the document's own counts settle most. "b e a t" stays as printed |
| Where | `LetterSpacingRepair` in `StructureBuilder.build`, before `TextRepair`, for documents with line breaks (`hasLineBreaks`); the same units as `TextRepair` (prose, admonitions, list items, captions, footnotes, figure text, contents entries, section titles); table cells neither changed nor used as document words | Hyphen candidates need whole words ("STA- TOR" in spaced text is fragments). A cell is a value |
| Project inputs | The word test (dictionary and project words) is passed by step 400 only, as split-word decisions are; steps 300 and 320 and the preview build without it | One rule for both repairs; the dictionary is a Spring bean the structure layer does not reach |
| Hyphen rule | `TextRepair` gains `SPELLED` (JOIN): the joined word passes the word test and at least one part does not. After `PREFIX`, before `UNSEEN` | Settles single occurrences such as "POSI-TION" without the joined word printed elsewhere; "pull-down" (both parts words) and prefix forms stay undecided. "STA-TOR" needs "stator" from the document or the project |
| Suggestions | `suggest()` is used only to report OCR-garbled words, never to change text | Suggestions change letters, which is how a name turns into a word |
| Table access | `JdbcClient` for the run and project tables | Ingestion tables, by the project's convention |

## Stage 0: measure (no code)

1. **Scope.** Count letter-spaced chunks per document with a share of single-letter words other than "a" and "I" above 3%:

```sql
SELECT d.original_filename,
       count(*) FILTER (
           WHERE regexp_count(c.text, '\m[b-hj-zB-HJ-Z]\M') * 100
                 > 3 * greatest(regexp_count(c.text, '\m\w+\M'), 1)) AS letter_spaced,
       count(*) AS chunks
FROM gata_chunks c
JOIN gata_documents d ON d.id = c.document_id
WHERE c.active
GROUP BY d.original_filename
HAVING count(*) FILTER (
           WHERE regexp_count(c.text, '\m[b-hj-zB-HJ-Z]\M') * 100
                 > 3 * greatest(regexp_count(c.text, '\m\w+\M'), 1)) > 0
ORDER BY letter_spaced DESC;
```

   `gata_chunks.document_id` is set by trigger from the run, so no join through runs is needed. Checked on Postgres: the page 4-6 text counts as letter-spaced, a clean paragraph of the same manual does not.
2. **Source.** Find the chunk (`text LIKE '%weathe r%'`), its run's `object_prefix` and its `first_page_idx`; open `<object_prefix>mineru/structured_content.json` in MinIO and confirm the block holds the spaces; copy the same page's text out of the PDF itself to see whether the text layer carries them.
3. **OCR comparison.** With stage 1 deployed: a test project holding after `parse_mineru` (200), the manual uploaded to it, the AUTO extraction preview saved, then `{"ocrMode": "OCR"}` on that document and a refresh of its run from step 200, and the preview saved again. Compared on the letter-spaced pages and on a few pages with tables and part numbers, with `parseMs` from step 200's details for the cost. The production project is not refreshed, because a refresh from step 200 redoes every model step.

- Done when the affected documents are listed and the source of the spaces is known.

### Stage 0 results (Peterbilt Trucks service manuals)

Scope, step 1: 15 documents have letter-spaced chunks, 1,886 of their 5,345 chunks.

| Group | Documents | Share of chunks |
|---|---|---|
| Whole document | medium duty operators (738/962), conventional operators 2017 (448/625), conventional maintenance (331/410), PACCAR auto start-stop (73/115), PACCAR steer axle 2018 (13/27, uploaded twice under two names) | 48–81% |
| Part of the document | PACCAR transmission (14/83), md_opman y53 (85/843), model 520 (57/650), model 579/567 (69/826), lfna220 covers (26/343), PX-9 (8/201), PX-7 (7/199), axle (3/26), 12-speed spec sheet (1/8) | 4–17%; not yet checked whether these are real hits or step lists and units |

What the conventional operators manual's chunks show (every chunk from page 1-1 to 4-60):

- **Prose** is letter-spaced throughout; headings, some NOTE blocks and the model-written table and figure descriptions are clean.
- **Numbers and values** are spaced too: "5 5 - 7 5 L b . i n . ( 6 . 2 - 8 . 5 N m . )", "1 -800-473-8372", "Section 995 1", "1 000/2000". The word repair (stage 6) never joins digits, so it would leave these as they are.
- **Page labels** are spaced ("1 - 1 7", "3 -2 1"), some pages take the revision footer as their label ("( 0 3/ 1 7 )"), and some only a bare chapter digit ("3", "4"). Page citations and "see page 2- 1 5" references are affected.
- **Section names** are spaced, and some list items became headings ("1 B l ow n > H itch Capacities", "6 D iesel Exhaust F l u id (D E F) > WARNING SYMBOLS").
- Line-end hyphens ("VEHI-cle") and words run together ("willcause") also occur, as in other documents.

Source, step 2: text copied from page 164 (printed 4-6) of the conventional operators manual in a PDF viewer is clean, words and numbers alike ("1000 rpm", "3-5 minutes"), and the footer reads "4-6 Y53-6076-1B1 (03/17)". The PDF's characters are right; the spaces come from how MinerU's text-layer reading decides where words end on this PDF.

MinerU's `structured_content.json` for that run (MinerU 4.4.5; PDF made by PTC Arbortext with PDFlib+PDI 9.0.3p4, 228 pages):

- The spaces are in MinerU's output: page index 163 reads "I n cold weathe r, fast e ng i n e…". GATA passes the text through as it is.
- 1,241 of the 1,258 text, list and title blocks over 40 characters are letter-spaced, on every page with text. No page is clean, so the whole document is affected, not some pages.
- Spaces before punctuation ("seconds ,", "e ng i n e .") occur 2,711 times.
- Page numbers alternate: even pages read clean ("3-40", "3-42"), odd pages spaced ("3 -4 1", "3 -43"); 135 of the 203 bottom page numbers have a space.
- The chapter thumb tab at the page edge ("4") is a `page_number` block too (64 pages), which explains the bare "3" and "4" labels; the footer "( 0 3/ 1 7 )" explains the date labels.
- The warning triangle is read as a title "A", which gives the "A WARNING!" lines in chunks.

Conclusion: two candidate fixes for the whole-document group, compared before choosing:

- **OCR** (stage 1): reads the rendered page; may misread small print, values and part numbers.
- **Re-reading the text layer with PDFBox** inside each MinerU block's box, as `PdfTextLayerProbe` already maps boxes for tables: exact characters, no model, if PDFBox finds the word breaks a viewer finds. Checked first with a page dump of page 164 (`PDFTextStripper`, default settings).

Decision: the PDFBox re-read is the main fix, checked on the whole corpus in stage 3 and built in stage 4; OCR is the second source for what it does not settle, and the OCR comparison (step 3) runs on the documents stage 3 leaves letter-spaced.

## Stage 1: per-document parse override (built and tested)

| File | Change |
|---|---|
| `V1_18__document_parse_options.sql` | `gata_documents.parse_ocr_mode`, `.parse_tier` (the override); `gata_ingestion_runs.parse_ocr_mode`, `.parse_tier` (what the last submission sent; a tier only with a mode). Codes checked, columns commented, runs twice |
| `MineruProperties` | `OcrMode` and `Tier` are catalogued `CodedValue`s (`parseOcrMode`, `parseTier`, each claiming its two columns), read in any case through `parse` (also their JSON creator; unknown text names the values). `ParseOptions.withOverride(ParseOverride)`: a null field keeps the configured value |
| `ParseOverride` (`mineru`) | Record `(ocrMode, tier)`, both nullable; `NONE`, `isEmpty()`. Also the PUT body |
| `MineruService` | `submit(source, options)`; `submit(source)` sends the configured options. The manifest is built by `taskRequest`, so it is tested without a server. The submit log names the OCR mode and tier |
| `ParseStepHandler` | At each submission: reads the document's override, records the merged options on the run (lease-guarded; a lost lease submits nothing), submits with them. Step details gain `ocrMode` and `requestedTier`, read back from the run so a resumed run has them too |
| `DocumentParseOptionsRepository`, `DocumentParseOptionsService`, `DocumentParseOptionsController` (`ingestion.settings`) | `GET`, `PUT`, `DELETE /api/v1/documents/{documentId}/parse-options`. The answer carries `override` and `effective` (what the next parse sends). A PUT with neither field is 400 pointing to DELETE. Rows in `claude/key-management-plan.md` |
| `ParseOptionsTest`, `MineruTaskRequestTest`, `ParseStepHandlerTest`, `DocumentParseOptionsServiceTest`, `DocumentParseOptionsAccessTest` | Override resolution; input in any case and the error text; the request body and response; the codes against V1_18's checks; the manifest with and without a tier; options recorded before submitting, configured options without an override, no submission after a lost lease, a resumed run reading nothing; 400 and 404; the endpoints for every kind of key |

- `ParseSource` is unchanged: the options are a parameter of `submit`, so existing callers and tests keep compiling.
- The access rows are a test class of their own rather than lines in `AccessMatrixTest`, so this delivery does not overwrite stage 2's change to that file.
- Checked here: `MineruProperties` and `ParseOverride` compiled against stand-in annotations, with the resolution, parsing, error texts and the migration's value lists checked as plain Java; the migration run twice on Postgres 16 against reduced tables, with refused values, the tier-without-mode check, the lease guard of the run update, and the constraint text in the form `CodedValueVerifier` parses. Not run here: Maven, Spring and Jackson are not reachable from the workspace.
- The override applies to the next parse: a new run (`POST …/documents?incrementRun=true`) or a refresh from step 200. OCR changes the text of every chunk, so nothing is reused from the earlier run.
- Done when `mvn test -pl gata-intake -am -Dtest="ParseOptionsTest,MineruTaskRequestTest,ParseStepHandlerTest,DocumentParseOptionsServiceTest,DocumentParseOptionsAccessTest,AccessRegistryTest,EnumCatalogTest"` passes, startup logs the coded values matching their checks, and the operator's manual, given `{"ocrMode": "OCR"}` and run again, has the page 4-6 block in clean words with the run showing `parse_ocr_mode = OCR`.

## Stage 2: word test (built and tested)

| File | Content |
|---|---|
| `pom.xml` (parent and `gata-intake`) | `org.apache.lucene:lucene-analysis-common` 10.6.0, version in the parent's properties |
| `gata-intake/src/main/resources/dictionaries/en_US.aff`, `en_US.dic`, `README_en_US.txt`, `README.md` | From `hunspell-en_US-2026.02.25.zip` (github.com/en-wl/wordlist, release `rel-2026.02.25`, the default size-60 build, not `-large`), unchanged and committed so builds stay offline. `README.md` names the release, the download URL and each file's SHA-256 |
| `.gitattributes` | `gata-intake/src/main/resources/dictionaries/* -text`, so Git never converts the dictionary's line endings |
| `WordTest` (`extraction.structure`) | Record implementing `Predicate<String>`: dictionary predicate, document words, project words; the short-word rule, `MAX_LENGTH` 64, `NONE`, `withDocumentWords`. Free of Lucene and Spring, so the structure layer stays pure |
| `SpellingProperties` | `gata.spelling.dictionary`, default `classpath:dictionaries/en_US` (`.aff` and `.dic` added). A prefix of its own because `TextNormalizationProperties` binds `gata.text` |
| `SpellingVocabulary` (`extraction.spelling`) | Spring bean; builds Lucene's `Hunspell` once (`ByteBuffersDirectory`, closed after construction; `ignoreCase` false); `spell(word)`, `wordTest(documentWords, projectWords)`, `location()`. An unreadable dictionary stops startup. Logs the load time and the size of the word file |
| `V1_17__project_words.sql` | `gata_project_words` (project, word, note, created, updated): lower case, 3 to 64 characters, no digit or space; letters only is checked by the API, because the database's character classes depend on its locale |
| `ProjectWordRepository`, `ProjectWordService`, `ProjectWordController` (`chunking`) | `GET /api/v1/projects/{projectId}/words` (READ), `PUT …/words/{word}` with an optional `{"note"}` (WRITE; stored NFC, lower case; adding again replaces the note), `DELETE …/words/{word}` (WRITE). `forDocument(documentId)` for step 400. Row in `claude/key-management-plan.md` |
| `WordTestTest`, `SpellingVocabularyTest`, `ProjectWordServiceTest`, `AccessMatrixTest` | The short-word rule against short dictionary entries; capitalization as written; inflected forms; the page 4-6 words joined; fragments refused; thread safety on virtual threads; a missing dictionary stops startup; word and note validation; the project-word endpoints for every kind of key |

- Checked here: the dictionary's answers for every word the tests use, with another Hunspell implementation (spylls) on the same files; `WordTest` and the word and note validation run as plain Java. Not run here: Maven Central is not reachable from the workspace, so nothing was compiled against Lucene or Spring.
- Done when `mvn test -pl gata-intake -am -Dtest="WordTestTest,SpellingVocabularyTest,ProjectWordServiceTest,AccessMatrixTest,AccessRegistryTest"` passes and the startup log shows the dictionary loaded.

## Stage 3: text-layer check (read-only) (built and tested)

What PDFBox makes of each block compared with MinerU, before anything in the pipeline changes. It replaces the one-page dump.

| File | Content |
|---|---|
| `TextLayerReader` (`extraction.textlayer`) | Opens the source PDF once; reads the text inside each MinerU box of a page in one pass (`PDFTextStripperByArea`, one region per block, sorted by position), boxes scaled to the displayed page as `PdfTextLayerProbe` does. Lines joined with a space, as MinerU joins them |
| `TextSourceComparison` | Pure: `SAME` (equal after whitespace normalization), `SPACING` (same letters, different breaks), `DIFFERENT` (other letters), `EMPTY` (PDFBox found under 3 characters). `letterSpaced(text)` is the stage 0 query's rule, so the counts match |
| `TextLayerCheckService`, `TextLayerCheckController` | `GET /api/v1/documents/{documentId}/text-layer-check?fromPage=&toPage=&verdict=&limit=`, pages 1-based as a viewer counts them; the latest parsed run. Summary over every checked block (per verdict; letter-spaced before and after), and up to `limit` blocks (default 50, at most 500) with both texts. `@Access(DOCUMENT, documentId, READ)`; 409 for a document not parsed or not a PDF |
| Blocks read | Paragraphs, titles, index entries and page furniture (headers, footers, page numbers). Lists (one box for several items), tables, images, equations and code are not read; blocks with formulas are reported, not compared |
| Tests | `TextSourceComparisonTest` (the page 4-6 texts from MinerU and the viewer copy; spaced values and page labels; ligatures and soft hyphens; letters that differ; a box that caught a neighbour's line; empty; the letter-spacing rule); `TextLayerReaderTest` (a generated letter page: two columns, a two-line paragraph joined into one line, a page number, an empty box, a page outside the document, region widening); `TextLayerCheckAccessTest` |

- The answer's summary: `blocks`, `verdicts` (count per verdict), `settled` (what a re-read would take), `mineruSpaced` and `pdfboxSpaced` (blocks letter-spaced in each reading), `withFormulas`, `withoutBox`. `blocks` lists each block's element index, 1-based page, kind, verdict, both texts, and whether each is letter-spaced.
- A glyph belongs to a box when its baseline start lies inside the box widened by 0.5% across and 0.3% up and down: enough for MinerU's rounding, short of the next block's first baseline.
- Checked here: `TextSourceComparison` compiled and run as plain Java (with a stand-in `StringCleaner` doing NFC, soft hyphens and ligatures) on every expectation of its test, and the line joining. Not run here: PDFBox and Spring are not reachable from the workspace, so `TextLayerReader`, the service and the tests that use them are first compiled in the build.
- Done when the check on the conventional operators manual shows most blocks `SPACING` with no letter-spaced text left in PDFBox's version, and a run over the 15 documents of stage 0 says, per document, how many blocks PDFBox settles and how many stay for OCR.

## Stage 4a: step `reread_text` (205), PDFBox as source (built and tested)

| File | Content |
|---|---|
| `Step` | `REREAD_TEXT(205, "reread_text", PARSING, no service)` |
| `V1_19__reread_text_step.sql` | The catalog row (upsert) and the PDF step list `{100,200,205,300,…}` with 205 optional. Runs twice |
| `StepTest` | The catalog checked against V1_10 and V1_19 together; the PDF list; 205 after `parse_mineru` and before `parse_authored` |
| `BlockReadings`, `PageReader` (`extraction.textlayer`) | The page loop, the blocks read, and the replace decision, shared by the check and the step; `PageReader` lets tests read from a map |
| `TextSourceComparison` | `fragments(text)` for the decision; `letterSpaced` keeps the stage 0 rule |
| `TextReplacements` (`mineru.content`) | `textlayer/replacements.json`: `{version, source, replacements: [{elementIndex, text}]}`; `applyTo(list)` swaps the text of paragraphs, titles and page furniture only, keeping kind, index and box |
| `ContentLists` | `load` applies the replacements; `loadOriginal` does not (step 205, the text-layer check). A replacements file of another version or unreadable stops the load, so no step chunks MinerU's text in one attempt and the replacement in the next |
| `TextRereadStepHandler` | Removes the run's `textlayer/` first; reads MinerU's original list; downloads the source; reads every page; stores the replacements when there are any. Details: `pages`, `blocks`, `replaced`, `verdicts`, `mineruSpaced`, `pdfboxSpaced`, `withFormulas`, `withoutBox`. Not a PDF: done, skipped in details. No MinerU output, or a PDF PDFBox cannot open: `Fail` (the optional step is skipped, the run goes on with MinerU's text). Object store errors: `Retry`. A lost lease stops the page loop |
| `TextLayerCheckService` | Uses `BlockReadings` on `loadOriginal`, so the check shows MinerU's text and exactly what the step replaces (`replace` per block, `settled` in the summary) |
| Tests | `BlockReadingsTest`, `TextReplacementsTest`, `ContentListsReplacementTest`, `TextRereadStepHandlerTest`, `StepTest`, `TextSourceComparisonTest` (word pieces) |

- Checked here: `BlockReadings`, `TextSourceComparison` and `TextReplacements` compiled with the real content-list types (`Block`, `ContentList`, `ElementRef`, `BBox`, `Span`, a `RichText` with the same `of` and `plain`) and run on every expectation of `BlockReadingsTest` and `TextReplacementsTest`; V1_19 run twice on Postgres 16 against reduced catalog and step-list tables. Not run here: PDFBox, Spring and Jackson.
- Runs keep the step list they were created with. A refresh copies the current list, so `POST /runs/{runId}/refresh?fromStep=reread_text` gives an existing PDF run the step; it then redoes steps 300 onward, so for documents with model results already, a new run (`incrementRun=true`) reuses what did not change.
- Hold: a project held after `parse_mineru` (200) stops before step 205; hold at `parse_authored` (210) to preview corrected text.
- Done when the conventional operators manual, refreshed from step 205, shows `replaced` close to the text-layer check's `settled`, its page 4-6 chunk reads "In cold weather, fast engine starting helps relieve…", the stage 0 query reports few letter-spaced chunks for it, and `gata-in search evaluate` on that manual's questions scores no worse.

### Stage 3 results (15 documents, from the stored MinerU output)

| Group | Documents | Letter-spaced blocks, MinerU → PDFBox | Settled |
|---|---|---|---|
| Spaced text layer | conventional maintenance, PACCAR auto start-stop, medium duty, conventional operators 2017 | 1,150 → 83; 314 → 95; 3,063 → 183; 1,894 → 103 | 59–66% of blocks |
| Clean text layer | the other 11 (steer axle 2018 twice, same numbers) | about equal in both (224 → 221, 170 → 168) | 0–6% |

- PDFBox removes 93–95% of the letter-spaced blocks in three of the four spaced manuals and 70% in auto start-stop.
- In the clean documents the count hardly moves, so those blocks are spaced in the PDF itself or are false positives of the stage 0 rule.
- `DIFFERENT` (10–23% of blocks) and `EMPTY` (5–12%) are as high in clean documents as in spaced ones, so they mostly measure the comparison, not bad text: `EMPTY` includes every page number of one or two characters. Samples of both decide what they hold before they count toward OCR.
- Each check took under 1.2 s.

### Re-run after stages 5 to 7

Six documents run again with `incrementRun=true` (`claude/scripts/gata-rerun-documents.ps1`): the four whole-document manuals, the steer axle manual 2018 (one copy) and model 520 as a clean control.

Baseline, letter-spaced active chunks by the stage 0 query before the re-run (same as stage 0):

| Document | Letter-spaced | Chunks |
|---|---|---|
| medium duty operators | 738 | 962 |
| conventional operators 2017 | 448 | 625 |
| conventional maintenance | 331 | 410 |
| auto start-stop | 73 | 115 |
| steer axle 2018 | 13 | 27 |
| model 520 (control) | 57 | 650 |

Search baseline: `gata-in questions sample --n 200 --seed 42` over the six documents, scored with `gata-in search evaluate` (holdout of the own question on, k 20, question weight 0.9); the same sample file is scored after the re-run.

| Mode | Hit @1 | @5 | @20 | MRR | Missed |
|---|---|---|---|---|---|
| VECTOR | 0.20 | 0.58 | 0.85 | 0.36 | 31 |
| KEYWORD | 0.11 | 0.23 | 0.25 | 0.15 | 151 |
| HYBRID | 0.21 | 0.64 | 0.86 | 0.38 | 28 |

Keyword search by chunk kind: TEXT (139 questions) 0.03 at 1, 0.14 at 20, 120 missed; FIGURE (53, model-written) 0.30 and 0.49, 27 missed; TABLE_DESCRIPTION (8) 0.25 and 0.50. The keyword list on body text is what the letter-spacing damages and what the re-run should move most.

First re-run (server with stage 4a, without stages 6 and 7): step 400's details carried no `letterSpacing`, so only step 205 repaired text. Letter-spaced chunks: medium duty 417 of 761, conventional 2017 228 of 508, maintenance 220 of 330, auto start-stop 48 of 102, steer axle 13 of 26, model 520 61 of 649. What step 205 leaves is mostly warnings, notes and list items ("You r ve h i cl e is eq u i p ped"), the text stage 6 repairs; some flagged chunks are clean and trip the stage 0 rule with single letters of units ("50° F (10° C)"). The documents are run again once the server has stages 6 and 7, the steer axle manual first to confirm `letterSpacing` in step 400's details.

Steer axle with stages 6 and 7: `documentSpaced` true, 38 texts repaired, 0 clauses repaired, 75 unresolved. The manual is bilingual and not letter-spaced: the stage 0 rule counted French elisions ("l'essieu", "d'abord"), and the repair took French function words ("de", "les", "ou") for fragments, joining "tous les" into the English word "tousles". Fixed in stage 6:

- `LetterSpacing.otherLanguage`: a text with at least 2 French or Spanish function words making 20% of its words (elided articles and accented letters count) is left out of every pass of the repair: not repaired, not counted toward the document gate or the document's words. Step 400's details carry `textsOtherLanguage`.
- Units of measure ("km", "psi", "rpm", "Nm") stand alone and are no fragments; spaced units join ("L b" as "Lb"). Capitals of two letters or more ("SAE") may stand alone as unknown words instead of being unread.
- On MinerU's text of the conventional operators manual: 3,695 clauses repaired, 15 ambiguous, 353 unresolved, 3 texts in another language; letter-spaced texts by the stage 0 rule 1,605 before, 300 after.

Second re-run (server at V1_21 with the language and unit rules), step 400's `letterSpacing`:

| Document | Texts repaired | Clauses repaired | Ambiguous | Unresolved | Other language | Document spaced |
|---|---|---|---|---|---|---|
| medium duty | 955 | 2,397 | 5 | 245 | 1 | yes |
| conventional 2017 | 550 | 1,378 | 6 | 168 | 0 | yes |
| conventional maintenance | 470 | 1,120 | 4 | 101 | 0 | yes |
| auto start-stop | 94 | 49 | 2 | 112 | 168 | yes |
| steer axle 2018 | 0 | 0 | 0 | 0 | 36 | no |
| model 520 (control) | 1 | 0 | 0 | 1 | 0 | no |

- The steer axle manual is no longer taken for letter-spaced, and its French is left alone.
- The search report of the same sample file scored every mode lower (VECTOR @20 0.47, MRR 0.20). The sample's expected pages are the labels before stage 5 ("3 -57", "4 - 1 2", "( 0 3/ 1 7 )", "5"); chunks now carry "3-57", so right hits do not count ("Fifth Wheel Lock Slider Adjustment Switch": the 3-57 chunk at rank 1, scored a miss). `claude/scripts/gata-fix-sample-labels.ps1` removes the spaces from the expected labels and leaves out questions whose label was a date or a lone chapter digit; the corrected file is scored, and compared with the baseline on the questions it keeps.
- Unresolved pieces (`…/spaced-fragments`): single letters of units and labels ("° F", "950 N.", "3432A-0032 R", "b."), words split at a slash or an edge hyphen ("i n boa rd/outboa rd", "l ow-", "-fri cti o n"), spaced French and Spanish in auto start-stop ("Arra nq u e a utomáti co"), and fully spaced lines where one unread piece at the end left every joined word as printed ("tra nsm ission i n n e u t ra l … c l u tc h p"). Fixed in stage 6:
  - The unread zone holds the unread pieces and one joined word on each side only when shorter than 6 letters.
  - Tokens are cut at a slash next to a letter and at a hyphen on a word's edge.
  - A single letter beside a number, a symbol or the line's edge may stand alone; capitals of one or two letters (5 in all at most) join as a spaced abbreviation ("D P F").
  - A text is also another language with at least 2 accents, elisions or function words of 4 letters or more making 10% of its words of 3 letters or more.
  - On MinerU's text of the conventional operators manual: 3,889 clauses repaired, 28 ambiguous, 124 unresolved, 3 texts in another language; letter-spaced texts by the stage 0 rule 1,605 before, 205 after. What remains: spaced names ("PETE RB I LT"), "FCC I D", a few ambiguous spans ("w i th o u t", "a n u n restra i n ed").

Third re-run (the four letter-spaced manuals, with these rules):

| Document | Clauses repaired | Ambiguous | Unresolved | Letter-spaced chunks (stage 0) |
|---|---|---|---|---|
| medium duty | 2,538 | 7 | 71 | 89 of 701 (738 of 962 at baseline) |
| conventional 2017 | 1,464 | 7 | 48 | 26 of 473 (448 of 625) |
| conventional maintenance | 1,178 | 5 | 30 | 85 of 307 (331 of 410) |
| auto start-stop | 54 | 2 | 7 | 5 of 62 (73 of 115) |

Search, on the 167 questions of the baseline sample whose expected labels map to the current labels (`gata-fix-sample-labels.ps1`), baseline → now:

| Mode | Hit @1 | @5 | @20 | MRR | Missed |
|---|---|---|---|---|---|
| VECTOR | 0.21 → 0.25 | 0.60 → 0.66 | 0.86 → 0.84 | 0.38 → 0.42 | 23 → 26 |
| KEYWORD | 0.11 → 0.08 | 0.25 → 0.34 | 0.27 → 0.38 | 0.17 → 0.18 | 122 → 104 |
| HYBRID | 0.23 → 0.26 | 0.67 → 0.69 | 0.88 → 0.87 | 0.41 → 0.44 | 20 → 21 |

- Keyword search on body text (112 TEXT questions): @20 0.15 → 0.39, missed 95 → 68. This is what letter-spacing damaged most.
- Keyword search on figure descriptions (47 FIGURE questions) dropped (@20 0.51 → 0.34): 12 questions it found are no longer matched, while vector search still finds most of them. Confirmed on page 3-22 of the medium duty manual: runs 2 to 4 carry the same figure descriptions, written at run 2, and run 1's differ (run 1's "High Beam indicator icon … stylized headlight shape" is gone). The sample's questions were written from run 1's wording, so a literal keyword match is lost; not a letter-spacing effect. The same page shows 5 of 10 icons named "Engine, Ether Start", a naming question for figure context on icon tables.
- Remaining unresolved pieces (`…/spaced-fragments`): line-end hyphens printed alone ("e n - gaged", "d iffe re n - ti a l"), apostrophes ("operator' s"), and terms the dictionary lacks ("u nd erbody", "i nte raxl e", "M e ri to r", "wi nte rfront", "g rabha nd les", "u nve nti l ated"). The first two are rules in `LetterSpacing`; the terms are project words, added by `claude/scripts/gata-add-project-words.ps1`. On MinerU's text of the conventional operators manual without project words: 3,903 clauses repaired, 28 ambiguous, 110 unresolved, letter-spaced texts 1,605 before, 202 after.
- 55 TEXT questions get no keyword result at all, before and after: the keyword query matches few chunks for a full question. A search question, not a text one.
- Decisions from these numbers: stage 4b stays deferred (no text left that OCR would fix); stage 9 stays optional. Stage 8 is built as model spacing decisions for unresolved and ambiguous clauses, together with the other fixes of the bundled re-run below.

## Stage 4b: OCR as second source, step `reread_ocr` (206)

Deferred: stage 6 repairs what PDFBox leaves in the four letter-spaced manuals, and OCR stays available per document through stage 1's override. Built only if the re-runs after stage 6, or the samples of `DIFFERENT` and `EMPTY` blocks, show text nothing else fixes; those samples also decide which blocks count as unsettled.

- **Step.** `reread_ocr` (206, phase PARSING, service MINERU), optional, PDFs only, after 205 and before `parse_authored` (210), so a run held at the last parsing step has it too.
- **Mode** `gata.text-layer.ocr.mode`: `off` (nothing), `report` (default: details say how many blocks are unsettled and whether the document is over the threshold; no parse), `auto` (over `gata.text-layer.ocr.min-unsettled-share`, a second MinerU parse with OCR). A document whose parse options set `ocrMode` OCR is handled as `auto`.
- **Unsettled blocks.** Blocks step 205 did not replace and that are letter-spaced in both readings, `DIFFERENT`, or `EMPTY`; step 205 lists their element indexes in its replacements file so step 206 needs no second PDF read.
- **OCR parse.** Submitted with stage 1's options (`ocrMode` OCR), its task recorded on the run like step 200's, output under `mineru-ocr/`. OCR blocks are aligned to MinerU's by page and box overlap.
- **Re-runs.** Documents are run again once, after this stage, with `incrementRun=true`, rather than after each stage.
- **Decision per block.**

  | PDFBox vs MinerU | OCR (when run) | Text used | Why |
  |---|---|---|---|
  | `SAME` or `SPACING`, PDFBox not letter-spaced | not needed | PDFBox | Exact characters, better word breaks |
  | `SPACING`, PDFBox still letter-spaced | same letters | OCR's spacing, checked with the word test | Both text-layer readings split words; the rendered page decides |
  | `DIFFERENT` | agrees with PDFBox | PDFBox | The text layer is right |
  | `DIFFERENT` | agrees with MinerU | MinerU | PDFBox read the box wrongly (overlap, rotation) |
  | `EMPTY` (no or broken text layer) | any | OCR | Nothing to read in the PDF |
  | all three differ | | MinerU, reported | Not guessed |

  Digits, part numbers and values keep the text layer's characters whenever it is readable.
- **OCR.** A second MinerU parse with OCR (stage 1's options) for documents above a threshold of unsettled blocks, stored under `mineru-ocr/` and aligned to MinerU's blocks by page and box overlap. Whether this runs automatically or on request is decided from stage 3's numbers.
- **Applying to ingested documents.** A refresh from step 205 keeps step 200's output; chunks change only where text changed.

## Stage 5: page labels (built and tested)

| File | Change |
|---|---|
| `PageLabels` | A page-number block at the left or right edge (ends within 60 of the left edge or starts within 60 of the right, 0..1000) and clear of the top and bottom 120 is a thumb tab and skipped. A label shaped like a revision date ("(03/17)", "03/2017") is skipped. A label read with spaces inside keeps its spaces removed when what remains is a label ("3 -4 1" becomes "3-41"); otherwise it stays as read. The rest (lowest block wins, footer fallback, sequence repair, gap filling) is unchanged |
| `PageLabelsFurnitureTest` | The tab skipped; the date that sat lower than the page number skipped; spaced labels joined, the document id left alone; a footer with the id or the date is no fallback; a page whose only number was the tab filled from its neighbours |

- Works with or without step 205: the step re-reads page numbers too, and this joins labels on runs where it did not run.
- Checked here: `PageLabels` compiled with the content-list types and run on every expectation of its test. The same rules applied to the conventional operators manual's `structured_content.json` (228 pages): chapter-page labels before 66, with 9 dates, 16 bare chapter digits and about 120 spaced labels; after 206, with 21 pages without a label (before the sequence repair, which numbers short gaps) and the roman "i".
- Labels are computed when the structure is built (steps 300, 320, 400) and stored with chunks at step 400, so ingested documents get them with a new run, or a refresh from step 205 or 400.
- Done when the conventional operators manual's chunks carry labels such as "4-6" and "3-41" only.

## Stage 6: letter-spacing repair (built and tested)

| File | Content |
|---|---|
| `LetterSpacing` (`extraction.structure`) | One text: tokens, clauses, two shortest-path readings per clause (cost: unread pieces, then unknown tokens; then most or fewest words; then the vocabulary), ambiguity, unread pieces, punctuation attached. `Settings(fragmentShare, minWords, maxJoin, minStandalone, documentShare)`, `count`, `repair` |
| `LetterSpacingRepair` | The section tree in three passes: document words and the document gate; the vocabulary (texts read without deciding ambiguous spans, those spans left out); the repair. `Result(root, clauses, summary)` |
| `SpacedClause` | Element index (-1 for a title), original, repaired, outcome, spans left as printed, fragments. `Outcome` REPAIRED, AMBIGUOUS, UNRESOLVED (`@Catalogued spacedClauseOutcome`) |
| `TextFields` | The text fields of a section tree the repairs read and change, the walk `TextRepair` uses, shared |
| `TextRepairInputs` | Split-word decisions, word test (null: no letter-spacing repair), settings |
| `StructureBuilder`, `StructuredDocument` | `build(list, conventions, inputs)`; the repair runs before `TextRepair` in documents with line breaks. `StructuredDocument` gains `spacedClauses` and `letterSpacing`; its shorter constructors stay. Edits listed in `STAGE6-CHANGES.md` |
| `LetterSpacingProperties`, `TextRepairInputSource` (`chunking`) | `gata.text-repair.letter-spacing.*`: `enabled` (true), `fragment-share` (0.25), `min-words` (8), `max-join` (10), `min-standalone` (4), `document-share` (0.3), checked at startup; a document's inputs: project decisions, `SpellingVocabulary` with the project's words |
| `V1_20__run_spaced_clauses.sql` | `gata_run_spaced_clauses`: run, clause no, element index, outcome, original, repaired, spans, fragments; checks tie spans and fragments to the outcome. Runs twice |
| `ChunkingStepHandler` | Builds with the inputs, replaces the run's clauses on every attempt; details `letterSpacing` (dictionary, documentSpaced, textsRepaired, documentWords, repaired, ambiguous, unresolved) |
| `SpacedClauseRepository`, `SpacedClauseController` | `GET /api/v1/runs/{runId}/spaced-clauses?outcome=&limit=`, `GET /api/v1/projects/{projectId}/spaced-clauses?outcome=&limit=`, `GET /api/v1/projects/{projectId}/spaced-fragments?limit=` (pieces of unresolved clauses over active runs, most clauses first, with a sample). READ. Rows in `claude/key-management-plan.md` |
| Tests | `LetterSpacingTest` (page 4-6 paragraph; "rel ieve"; long single readings; "a part" kept; "b e a t" ambiguous and then decided by a vocabulary; "fol lowi ng"; "Pe te rb il t" left with the rest repaired, then joined as a document word; values and part numbers; "(DEF)"; "a nti-lock"; clean text; lines; gate; settings), `LetterSpacingRepairTest` (document word from a cover, spaced document with its title and short texts, clean document unchanged and the same object, code untouched, summary), `StructureBuilderLetterSpacingTest`, `SpacedClauseMigrationTest`, `SpacedClauseAccessTest` |

- Steps 300 and 320 and the extraction preview build without a word test, so they see the text as step 205 left it; only chunks carry the repair. Their section paths of spaced headings stay as printed.
- Checked here: the structure classes compiled (Java 21, `-Xlint:all`, no warnings) against stand-ins for the types they use; `LetterSpacingTest` and `LetterSpacingRepairTest` run with the SCOWL dictionary through spylls in place of Lucene, 21 of 21 passing; V1_20 run twice on Postgres 16, the repository's insert and queries run, refused rows checked, every column commented. Not run here: Spring, Jackson, Lucene, the build.
- Run on MinerU's own text of the conventional operators manual (2,168 texts, before step 205, the hardest case): letter-spaced texts by the stage 0 rule 1,605 before, 324 after; 1,708 texts repaired; clauses 3,613 repaired, 14 ambiguous, 451 unresolved, mostly single letters of values and units ("L b", "N m") and abbreviations ("RKE", "ESC", "ATC", "kPa"). Remaining spacing: words joined by a slash ("ma rke r/cl ea ra n ce"), apostrophes ("you ’ l l"), unknown words ("i nte raxl e").
- Done when the conventional operators manual, run again with step 205, stores the page 4-6 chunk as clean words, the stage 0 query reports few letter-spaced chunks for it, `GET …/spaced-fragments` shows the names and abbreviations to add as project words, and `gata-in search evaluate` on that manual's questions scores no worse.

## Stage 7: `SPELLED` in the hyphen repair (built and tested; checked on the bundled re-run)

| File | Change |
|---|---|
| `SplitWord.Rule` | `SPELLED` (JOIN), after `HYPHENATED_MORE_COMMON`, with label and description |
| `TextRepair` | `repair(root, decided, wordTest)`; the rule when the joined word never appears: the word test knows the joined word and not both parts (parts as printed, so the short-word rule applies). Before `RECURRING_COMPOUND`, so "STA-TOR" printed on every page joins once "stator" is a project word. After a project decision, `PREFIX` and the vocabulary rules. Without a word test the rules are as before |
| `StructureBuilder` | Passes `inputs.wordTest()` to `TextRepair` |
| `V1_21__split_word_spelled_rule.sql` | The rule check with `SPELLED`; comments on `rule` and `joined_count`. Runs twice |
| `TextRepairTest` | "POSI- TION" and "HYDRAU-LIC" joined by `SPELLED`; "pull-down" and "in-to" not; "STA-TOR" three times with "stator" a project word joined; `PREFIX`, `HYPHENATED_MORE_COMMON` and `DECIDED` still first; no word test, no change; V1_21's check holds every rule |

- The project's split-word decisions endpoint (`…/split-words/decide`) asks the model only about UNDECIDED forms, so it has fewer to ask.
- Checked here: `TextRepair` and `SplitWord` compiled against stand-ins and the new test cases run; V1_21 run twice on Postgres 16, `SPELLED` accepted and an unknown rule refused.
- Done when a project's `GET …/split-words?decision=UNDECIDED` count drops on re-ingestion, and the forms it moved to JOIN by `SPELLED` are checked by hand on one manual.

## Stage 8: model spacing decisions (built and tested)

What the dictionary repair leaves (`UNRESOLVED` and `AMBIGUOUS` clauses) is given to the project's language model, which places the word breaks. The model only removes spaces: a reading whose letters differ from the clause's with whitespace removed is refused, by the code and by the table's check. Decisions are stored per project and applied by step 400, like split-word decisions, so chunking stays deterministic and works without the model server.

| Topic | Decision | Reason |
|---|---|---|
| Same letters | A reading is stored only when it equals the printed clause with whitespace removed; the table's CHECK compares both with `regexp_replace(…, '\s', '', 'g')` | The model cannot change a letter, value, name or warning; its worst error is a wrong boundary, the same risk as the dictionary repair |
| Key | The clause as `LetterSpacing` splits it, whitespace runs as one space: the same printed clause in any document of the project gets the same reading | Decisions follow the text, not a run; a re-run and other documents reuse them |
| What is asked | Clauses of active runs whose outcome is `UNRESOLVED` or `AMBIGUOUS` and that have no decision; each with the clause before and after it from its text | The repair's residue only; context settles "a re worki ng" |
| Applied | `LetterSpacing` looks the clause up before its own readings; a decided clause is reported `DECIDED` | The model's reading wins over a guess and over leaving the clause as printed |
| Word candidates | Words of stored readings the word test does not know, with counts, listed for review; a reviewer adds them as project words | A project word fixes every occurrence in every document, not only the clauses asked about ("underbody", "interaxle") |
| Asked when | On request (`POST …/spaced-clauses/decide`), not inside the pipeline | Same as split-word decisions; the clauses already stored by a run can be decided before the next run, so one run applies them |

| File | Content |
|---|---|
| `V1_23__spacing_decisions_and_terms.sql` | `gata_spacing_decisions` (id, project, clause key, reading, source `MODEL`/`REVIEWER`, model, prompt version, created, updated; unique project and key; the same-letters CHECK). `gata_run_spaced_clauses.outcome` gains `DECIDED`. Comments; runs twice |
| `SpacedClause.Outcome` | `DECIDED` |
| `LetterSpacing`, `LetterSpacingRepair`, `TextRepairInputs` | The decisions map in the inputs; looked up per clause before the readings; a decided clause's words count toward the vocabulary |
| `TextRepairInputSource` | Loads the project's decisions with its words |
| `SpacingJudge` (`chunking`) | Like `SplitWordJudge`: a batch of clauses with their context; JSON schema `{decisions: [{id, reading}]}`; an empty reading means unsure |
| `SpacingDecisionService`, `SpacingDecisionRepository`, `SpacingDecisionController` | `POST /api/v1/projects/{projectId}/spaced-clauses/decide?limit=` (WRITE; asks in batches; answers asked, stored, refused for other letters, unsure, and the word candidates); `GET …/spacing-decisions?source=&limit=`, `PUT …/spacing-decisions` `{"clause", "reading"}` (REVIEWER; same-letters checked, 400 otherwise), `DELETE …/spacing-decisions/{id}`; `GET …/spacing-decisions/word-candidates`. Rows in `claude/key-management-plan.md` |
| Tests | `SpacingDecisionTest` (same letters accepted and refused, keys of differently spaced clauses), `LetterSpacingTest` (a decision applied first, reported `DECIDED`), `SpacingJudgeTest` (request schema, an unsure answer, a reading with a changed letter refused), `SpacingDecisionMigrationTest` (the CHECK refuses other letters), `SpacingDecisionAccessTest` |

- Delivered with the acronym harvest as `V1_23__spacing_decisions_and_terms.sql`; edits by hand to `StructureBuilder` (pass `inputs.spacingDecisions()`) and `ChunkingStepHandler` (`decided` in the details) are listed in `STAGE8-CHANGES.md`.
- Settings `gata.spacing-decisions.*`: `batch-size` (10), `max-tokens` (8192), `max-clauses` (500 per request), `scan-limit` (20,000 stored clauses read to find the open ones).
- Checked here: the structure classes, the judge and the service compiled against stand-ins; `LetterSpacingTest`, `LetterSpacingRepairTest` and `SpacingDecisionTest` pass with the SCOWL dictionary through spylls; V1_23 run twice on Postgres 16 with its checks refusing readings of other letters, unchanged readings and model rows without a version. Not run here: Spring, the LLM client, the access test, `StructureBuilderSpacingDecisionTest`.
- Done when the clauses stored by the last run of the four manuals are decided, the word candidates reviewed, and the next run reports `DECIDED` clauses and fewer `UNRESOLVED`.

## Stage 8b: the repairs in steps 310 and 320 and the preview (edits by hand, listed in `STAGE8-CHANGES.md`)

Steps 310 and 320 and the extraction preview build the structure without the word test and the decisions, so section paths of spaced headings, figure context and stored tables carry text as step 205 left it, while chunks carry the repaired text.

- `TableReextractionStepHandler`, `TableExtractionStepHandler` and the extraction preview pass `TextRepairInputSource.forDocument` (and the run's language filter) to `StructureBuilder`, as step 400 does; one structure for every step.
- Cost: figure context and section paths change in the letter-spaced manuals, so their figure descriptions, context lines and questions are written again on the next run (model time for every figure of those manuals), and the evaluation sample's figure questions lose their wording again.
- The icon tables (page 3-22 of the medium duty manual names 5 of 10 icons "Engine, Ether Start") are a question of which text a figure takes as context, not of spacing; looked at with the new descriptions.
- Done when the conventional operators manual's figure chunks carry repaired section paths ("Diesel Exhaust Fluid (DEF)", not "D iesel Exhaust F l u id (D E F)").
- Built in `STAGE8C-CHANGES.md`: steps 310 and 320 build with `TextRepairInputSource.forDocument(ctx.documentId())`; the extraction previews (`ProfileRecommendationService.preview`, `previewDraft`) build with the document's inputs through `ProfileEvaluation.of(list, conventions, inputs)`. `recommend` builds without them: it builds every sample under every profile, and the comparison of scores does not need the repair.

## Stage 8c: split pieces (built and in production)

A letter-spaced document's text is repaired only when it has a fragment (a piece of 1 to 3 letters no word test knows). "Noise Control System - Mai ntenance Log" has none: "Mai" is a dictionary word and "ntenance" long enough to pass for a name. `LetterSpacing.Counts` counts splits (neighbouring pieces with nothing printed between them that join into a known word that at least one of them is not); in a letter-spaced document a text with a split is repaired, and gives no document words.

- On MinerU's raw text of the conventional operators manual: 23 more texts repaired, all headings and short lines ("STAN DARD GAUGES", "Truck I nformation", "Transm ission Retarder", "I ndex").
- Run 6 of the conventional 2017 and maintenance manuals: no title or text left split ("Mai ntenance Log" joined); unresolved (6, 5), decided (40, 30) and garbled texts (4, 1) as in run 5.
- Steer axle 2018, run 6 (first with the language filter): not letter-spaced; 13 Spanish and 12 French texts and 3 + 3 tables dropped; 12 chunks left. The dropped sections include "© 2018 PACCAR inc. - All Rights Reserved", an English title, not yet checked for English text under it.

## Bundled re-run

The fixes that change what steps 310 to 400 produce go into one run of the affected documents:

1. Build and deploy: stage 6 rules (line-end hyphens, apostrophes), stage 8, stage 8b, stage 9, the acronym harvest (`claude/acronym-glossary-plan.md`, stage 1) and the language filter (`claude/project-language-plan.md`).
2. Add the project words (`claude/scripts/gata-add-project-words.ps1`).
3. `POST …/spaced-clauses/decide` over the clauses the last run stored; add the reviewed word candidates as project words.
4. Run the four letter-spaced manuals and the steer axle manual again (`incrementRun=true`).
5. Check: step 400's `letterSpacing` (with `decided`), `language`, `terms` and `garbled`; `GET …/garbled-documents`; the stage 0 query; `…/spaced-fragments`; `other-language-chunks.sql`; `GET …/split-words?decision=JOIN` filtered to rule `SPELLED` (stage 7's check); a new question sample for search, since figure questions are written again.

### Bundled re-run results (run 5 of each letter-spaced manual)

`POST …/spaced-clauses/decide` over the 130 open clauses: 89 readings stored; the rest refused (readings that changed more than spaces) or left unread, asked twice; one chat call ran into the 10-minute request timeout.

| Document | Decided | Repaired | Ambiguous | Unresolved (run 4 → 5) | Tables described again | Acronym pairs | Garbled texts |
|---|---|---|---|---|---|---|---|
| medium duty | 68 | 2,529 | 5 | 71 → 14 | – | 39 (33 short forms) | 3 of 3,877 |
| conventional 2017 | 40 | 1,471 | 2 | 48 → 6 | 17 | 34 (28) | 4 of 2,400 |
| conventional maintenance | 30 | 1,177 | 1 | 30 → 5 | 50 | 18 (17) | 1 of 1,611 |
| auto start-stop | 5 | 54 | 0 | 7 → 4 | 0 | 4 (3) | 0 of 192 |

- Unresolved clauses over the four manuals: 156 → 29.
- Language filter, auto start-stop: 108 French and 105 Spanish texts and 7 tables dropped (one Spanish text named Portuguese); 61 chunks left, 2 flagged by the stage 0 rule.
- Garble report: no manual has more than 4 garbled texts, so none is an OCR candidate.
- No acronym came from a table (`fromTables` 0 in every manual).
- Step 320 builds with the repair inputs (stage 8b in `TableExtractionStepHandler`): tables whose caption or section path the repair changed are described again (the content hash covers both), and no table-description chunk of the three manuals run after the fix starts with a spaced title.
- Stage 0 rule, chunks flagged by kind: conventional 2017 TEXT 8 of 273, FIGURE 13 of 175, TABLE_DESCRIPTION 1 of 16; maintenance TEXT 41 of 210, TABLE_DESCRIPTION 24 of 48, TABLE_ROWS 6 of 10, FIGURE 2 of 36. A sample of the medium duty manual's 76 flagged chunks held one spaced text (a table title from step 320 before the fix); the rest were single letters that belong (VIN codes, "X" marks of maintenance schedules, "50° F", figure callouts).

## Stage 9: garbled-text report (built and in production)

| File | Content |
|---|---|
| `GarbleReport` (`extraction.structure`) | Pure, over the tree after every repair. Counted words: letters only, at least 3 letters, no capital. A text field is garbled with at least `min-words` (5) counted words of which `min-share` (0.2) fail the word test (dictionary and project words; not the document's own words, which would take a misreading repeated on every page for a name). The failing words of garbled texts, the most frequent first; the first `max-words` get the dictionary's suggestions, and the suggestions that occur as words of the document's readable texts. French and Spanish texts are left out |
| `GarbleProperties`, `GarbleReporter` (`chunking`) | `gata.garble-report.*`: `enabled` (true), `min-share` (0.2), `min-words` (5), `max-words` (200 per document), `max-suggestions` (5), `time-limit` (100ms per word); the project's word test and `SpellingVocabulary.suggest(word, timeLimitMs)` |
| `V1_24__run_garbled_words.sql` | `gata_run_garbled_words`: run, word, occurrences, element indexes, suggestions, the document's suggestions (a subset, checked), whether suggestions were asked. Replaced on every attempt of step 400. Runs twice |
| `GarbledWordRepository`, `GarbledWordController` | `GET /api/v1/runs/{runId}/garbled?top=`, `GET /api/v1/projects/{projectId}/garbled-documents` (documents ranked by garbled words over their active runs). READ. Rows in `claude/key-management-plan.md` |
| Step 400 | Details `garbled`: texts, garbled texts, counted and failing words, words, suggested, words with exactly one suggestion the document uses. Edits by hand to `ChunkingStepHandler` and `SpellingVocabulary`, listed in `STAGE9-CHANGES.md` |
| Tests | `GarbleReportTest` (a misread block with its suggestions and the one the document uses; readable text, names and short words; the word limit; French left out), `GarbleMigrationTest`, `GarbledWordAccessTest` |

- Nothing in the text changes. On the conventional operators manual's text after the letter-spacing repair: 5 garbled texts of 2,165, 12 words, all leftover fragments ("nte", "psh"): no OCR candidate.
- Done when the report over the Peterbilt project ranks its documents, and on a sample of its words the share where the single suggestion the document uses is right is judged by hand. Whether to apply such suggestions is decided from that.

## Stage 10: documentation (in progress)

Done: `claude/chunk-quality.md` (part "Letter-spacing repair": step 205, the repair, its endpoints and settings; `SPELLED` in the rule table), `claude/step-outcomes.md` and `claude/llm-lane-plan.md` (the PDF step list with 205), `claude/mineru4-upgrade.md`, `claude/enums.md`, `claude/key-management-plan.md`. Still open: `claude/dev-runbook.md` and `claude/mineru-content-list-extraction.md`, written with the re-run's results as the worked example.

- `claude/chunk-quality.md`: a part "Text sources" (the text-layer check, step `reread_text`, the decision table, OCR as second source), a part "Letter-spacing repair" (gate, word test, clause rule, ambiguity, project words and decisions, endpoints, settings), the `SPELLED` rule, the garble report.
- `claude/mineru4-upgrade.md`: step 205 beside step 200 (done with stage 4a).
- `claude/step-outcomes.md` (section 1) and `claude/llm-lane-plan.md` (the lane table): the PDF step list with 205, optional.
- `claude/chunk-quality.md`: step 400's `letterSpacing` details and the spaced-clause endpoints beside the split-word ones.
- `claude/mineru-content-list-extraction.md`: the letter-spacing observation beside the hyphen and OCR items.
- `claude/dev-runbook.md`: setting a document's parse override and re-running it; adding project words.
- `claude/gata-in-plan.md`: `gata-in documents parse-options`, `gata-in words add|list|remove`, `gata-in runs spaced-clauses` if the commands are added.

## Applying to documents already ingested

The repair changes chunk text, so affected documents need a new run (`POST …/documents?incrementRun=true`): unchanged chunks reuse the earlier run's questions, context lines and vectors, and only repaired chunks call a model. A document switched to OCR changes everywhere and is processed in full.

## Open points

- **License review.** The library and word-data choice above rests on the published license texts; have them confirmed by whoever signs off third-party components for Peaxy products.
- **Automatic OCR choice.** Deferred with stage 4b: stage 3's numbers showed PDFBox fixes 93–95% of the letter-spaced blocks in three of the four spaced manuals, and stage 6 takes most of the rest.

- **Lines spaced letter by letter.** A line printed one letter at a time ("t ra n s m i s s i o n i s n ot s h i ft i n g , t h e n i t") has readings of equal word count ("is not" / "i snot", "then it" / "the nit"); the ambiguity check compares the readings with the most and the fewest words and does not see them, and the tie is broken by the sum of vocabulary scores, which a very frequent word ("the") can tip. Step 205 removes most such lines; a tie-break on the rarest word, as the ambiguity rule uses, would settle the rest.
- **Steer axle copyright section.** The language filter dropped the section titled "© 2018 PACCAR inc. - All Rights Reserved". Check with `other-language-chunks.sql` whether English text went with it; if so, the section decision needs to weigh its title, which matters for any manual with a copyright page before translated chapters.
- **Stage 0 rule on table descriptions.** Maintenance run 6 flags 27 of 48 table-description chunks; most likely table cells ("X" marks, single letters, units) in the model-written text, not spacing. If a sample confirms it, the rule should skip table rows.
- **Medium duty run 6.** Not in the run 6 results; run 5's numbers stand for it.
- **Search evaluation.** A new question sample against the baseline, since figure questions were written again.
- **Spaced numbers in running text.** Settled by the text-layer re-read where PDFBox reads them; the word repair never joins digits, because list numbers and values sit next to each other ("2 Check", "6 . 2").
- **Table cells.** Letter-spaced cells are left as printed. If stage 0 finds them, a cell-level repair with stricter rules (no short words joined across a column value) is the next step.
- **Acronym glossary.** Planned in `claude/acronym-glossary-plan.md`; its harvest runs at step 400 after the repairs.
- **Section of the example hit.** The page 4-6 chunk sits under "46 Power Take-off (PTO), Forward > Cold Weather": item 46 of the switch list on page 3-62 was taken as a heading, and the sections after it inherited it. The warning triangle read as a title "A" is a second structure problem of these manuals. Both are for the manuals' extraction profile, after the text is clean.
