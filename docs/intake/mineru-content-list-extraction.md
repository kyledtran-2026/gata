# MinerU content list: findings and extraction design

How GATA reads MinerU's `content_list_v2.json` and turns it into a section tree for chunking (step `chunk`, 400), table extraction (steps `reread_table_pages`, 310, and `extract_tables`, 320), and image context (step `describe_images`, 300), and how each project chooses the rules for its documents. The findings come from 12 parsed documents: 11 AWE technical-manual volumes (SG818-SZ-MMM-010 to -080, 28 to 1,266 pages each) and one commercial manual (NETGEAR WNR854T setup manual).

## 1. What MinerU produces

### One schema for every document

All 12 files share one schema. The top level is an array with one entry per PDF page, including pages that produced nothing (blank pages and many foldout pages: 467 of 954 pages in -061 are empty). Each page is an array of blocks `{type, content, bbox}`.

| Block type | Count (all files) | Content fields |
|---|---|---|
| paragraph | 31,668 | `paragraph_content` |
| page_header | 8,305 | `page_header_content` |
| title | 8,270 | `title_content`, `level` |
| page_number | 6,012 | `page_number_content` |
| page_footer | 5,410 | `page_footer_content` |
| image | 4,153 | `image_source.path`, `image_caption`, `image_footnote` |
| table | 3,451 | `image_source.path`, `table_caption`, `table_footnote`, `html`, `table_type`, `table_nest_level` |
| page_aside_text | 447 | `page_aside_text_content` |
| index | 383 | `list_type`, `list_items` |
| list | 325 | `list_type` (`text_list`, `reference_list`), `attribute`, `list_items` |
| chart | 293 | `image_source.path`, `content`, `chart_caption`, `chart_footnote` |
| page_footnote | 36 | `page_footnote_content` |
| equation_interline | 35 | `math_content`, `math_type`, `image_source.path` |
| seal | 6 | `image_source.path`, `seal_content` |
| code | 5 | `code_caption`, `code_content`, `code_footnote`, `code_language` |
| algorithm | 4 | `algorithm_caption`, `algorithm_content`, `algorithm_footnote` |

Text fields are span lists. Only two span types occur: `text` and `equation_inline` (LaTeX). List items have `item_type: "text"` with `item_content` spans. `bbox` is `[x0, y0, x1, y1]` on a 0..1000 scale per page, so positions compare across page sizes.

What varies between documents is not the format but how each document marks its structure. That is what extraction profiles describe (section 3).

### Findings that shape extraction

1. **Title blocks are not headings.** In the AWE volumes most `title` blocks are admonition labels: 1,916 of 2,230 titles in -030 are DANGER, WARNING, CAUTION, or NOTE. MinerU's `level` is only 1 or 2 and does not follow the hierarchy. The real hierarchy is in the paragraph numbers, and the numbered heading is the start of a paragraph: "6-10.1.1.2 Main Deck Flush Hatch Dog Wedge. Perform the following procedure ...". Every troubleshooting fault in -020 is one ("5-5.484 E609-VEHICLE PINNING SECONDARY A/D DRIVE HARDWARE FAULTED, ...").
2. **Admonitions precede the step they govern.** A label (`title` "DANGER", or "ADANGER" when the warning triangle is read as an "A") is followed by an indented paragraph. MinerU sometimes delivers the text as a `list` block or as an indented `title`. Vendor manuals use inline forms ("Caution: ...", "ATTENTION").
3. **`page_footnote` holds body text.** Procedure steps at the bottom of a page are filed there ("b. Jog elevator ..."), so footnotes are kept as body text.
4. **Page furniture carries metadata.** The printed page label ("6-11", "K-3", "FP-3 / (FP-4 Blank)") is the citation readers use. Bound-in vendor manuals print a second page number above the AWE one; the lowest number on the page is the AWE label. The "Page 2-302" column of the list of warnings is also filed as `page_number` and is not a label. In foldout volumes the footer holds the figure title ("Figure FO-45 Platform, LS4 (Sheet 3 of 11)") of an uncaptioned drawing.
5. **Empty table HTML has two meanings.** MinerU merges a table that runs over several pages into the first part's HTML and leaves the continuation blocks with `html: ""` (Table 7-1 in -040 has 189 rows in a box 213 units high). It also leaves `html` empty when it fails to read a page. In -040, Table 7-8 has 40 rows on its first page and five continuation pages with no rows anywhere. The parts-list volume -040 has 153 incomplete tables (217 pages without rows); -010 has 55.
6. **Captions sometimes arrive as titles** ("Table 7-215 OVHD Large Door ..." as a `title` before an uncaptioned table). Continued tables carry "- Continued" or repeat the label.
7. **Charts are images.** `chart.content` is empty in all 293 charts; their meaning has to come from the vision model (step `describe_images`, 300).
8. **Appendix volumes bind in vendor manuals.** -070 and -080 contain Rockwell, ProSoft, and other manuals with title-case headings, their own "Chapter 1" and "Appendix A", their own contents pages (whose lines MinerU reads as titles), and sometimes their own military-style numbering ("5-1" inside appendix D). Several AWE appendix headings never reach the text (appendices J to N in -080); the page-label prefix is the only sign of them.
9. **Split paragraphs are rare.** A paragraph broken by a page or column break shows as two paragraphs, the second starting in lower case (17 cases at page breaks in the whole set).
10. **Hyphens from line breaks remain** ("STA-TOR", "POSI-TION"). Removing them everywhere would also break real compounds ("DE-ENERGIZED", "pull-down"), so a form is rejoined only on the evidence of the document and the project (`claude/chunk-quality.md`).
11. **OCR quality varies.** Some passages are garbled ("Som  these command keys are ot listedn themenu").

## 2. Design

Three packages, separated by what they know:

| Package | Knows | Contents |
|---|---|---|
| `net.peaxy.gata.intake.mineru.content` | MinerU's file format | `ContentListReader`, `ContentList`, sealed `Block` (one record per block type), `RichText`/`Span`, `ElementRef`, `BBox`, `HtmlTable` |
| `net.peaxy.gata.intake.extraction.structure` | Document structure | `DocumentConventions`, `TextRules`, `PageLabels`, `StructureBuilder`, `StructuredDocument`, `Section`, sealed `Unit`, `Caption`, `Diagnostic`, `MarkdownRenderer` |
| `net.peaxy.gata.intake.extraction.profile` | Rules per document family | `ExtractionProfile`, `ProfileParser`, `PatternConventions`, built-in profiles, storage, scoring, recommendation, and the resolver the structure steps use |

A change in MinerU's format touches only the first package; a new document family needs only a new profile file.

### Reading

`ContentListReader.read(InputStream, JsonMapper)` parses the file into plain maps and lists with `readValue(in, Object.class)` and walks them into `Block` records. Nothing is dropped or reinterpreted at this layer. Every block gets an `ElementRef` with its page index, bbox, and `elementIndex`: its position among all blocks of all pages, furniture included. `gata_images.element_index` and chunk provenance use this index, so steps `describe_images` (300) and `chunk` (400) both read through `ContentListReader` to agree on it.

`HtmlTable` parses MinerU's table HTML subset (`tr`, `td` with `rowspan`/`colspan`, `img`, `eq`, five entities) into a rectangular grid. A rowspan value is repeated into each row it covers so every row reads on its own; colspan cells stay empty.

### Conventions

`DocumentConventions` classifies the text of a title or paragraph into a `LineRole`: `Heading`, `Admonition`, `Continuation`, `CaptionLine`, `Noise`, or `Body`. It also maps page labels to chapter keys and judges whether a numbered heading fits the open chapter. Its one implementation, `PatternConventions`, reads these rules from an extraction profile (section 3).

Rules that describe how MinerU renders any document are in `TextRules` and apply under every profile: admonition labels, continuation titles, captions read as titles, noise (blank-page notices, index letters, column headers such as "Page 6-272"), procedure steps, and splitting a run-in heading from its body at the first sentence end that is not an abbreviation.

### Building

`StructureBuilder` applies the layout rules that hold for every document:

- Page furniture is removed from the body after page labels and footer figure titles are read from it. Footnotes stay as body text.
- An admonition label takes the next paragraph, list, or indented one-line title as its text, plus further paragraphs at the same indent when that indent is right of the page's body margin (measured per page, because facing pages have different margins).
- Headings open sections on a stack by depth. An unnumbered heading goes one level below the innermost numbered section. A title right after a bare "CHAPTER 6" completes that heading.
- A numbered heading that does not fit the open chapter ("5-1" in appendix D) becomes an unnumbered heading when it has a short title, else body text.
- Where page labels change to a later prefix that recurs on the following pages, a chapter or appendix is opened if none with that key is open. A real heading found later renames it.
- A paragraph ending without sentence punctuation is joined with a following paragraph that starts in lower case.
- A table without HTML after a table on one of the previous two pages is a continuation. It is marked MERGED_INTO_FIRST when the extracted parts hold more rows than their boxes can show at 12 units per row, else NOT_EXTRACTED with a diagnostic. A table with HTML continues the previous one when its caption says so, repeats the label, or has no caption, starts near the top of the next page, and has the same columns.
- A caption read as a title labels the uncaptioned table or figure after it. An uncaptioned figure on a page whose footer is a figure title takes that title. Small uncaptioned images are marked as decorative candidates for step `describe_images` (300).

### Output

`StructuredDocument` holds the document title, the document id (the header printed on most pages, "SG818-SZ-MMM-030"), the conventions used, page labels, diagnostics, and the root `Section`. A section has kind, number, title, depth, a `synthetic` flag (opened from page labels), its own units, and children. `sections()` lists every section with its ancestors; `SectionPath.breadcrumb()` gives "CHAPTER 6 CORRECTIVE MAINTENANCE > 6-4 GENERAL PROCEDURES FOR CORRECTIVE MAINTENANCE > 6-4.3 Platform Maintenance Extension (PME) Installation - (Organizational)".

Units are `Prose`, `Admonition`, `ListUnit`, `Table` (grid, caption, and per-page `TablePart` status with image path), `Figure`, `Equation`, `Code`, and `Navigation` (contents lines). Each lists the `ElementRef`s it came from. `MarkdownRenderer` renders admonitions as block quotes with the label in bold, tables as GFM with a note naming pages whose rows were not extracted, and skips contents pages and decorative images.

## 3. Extraction profiles

### Format

A profile is a YAML file with the rules for one document family. Built-in profiles ship in `gata-intake/src/main/resources/extraction-profiles/`: `mil-std` (the AWE manuals) and `generic` (title-block headings, optional decimal numbering). A legal or scientific profile is another file of the same shape.

```yaml
name: legal                      # lowercase letters, digits, ".", "_", "-"
description: Contracts and agreements
structure:
  headings:                      # tried in order; the first match decides
    - kind: CHAPTER              # CHAPTER, APPENDIX, SECTION, NUMBERED, TITLED
      in: [TITLE, PARAGRAPH]     # MinerU blocks the rule applies to
      pattern: '^ARTICLE\s+(?<number>[IVXLC]+|\d+)\b[\s.:-]*(?<title>.*)$'
      depth: 1
      heading: 'ARTICLE {number} {title}'
    - kind: NUMBERED
      in: [TITLE, PARAGRAPH]
      pattern: '^(?:Section\s+)?(?<number>(?<parts>\d+(?:\.\d+){1,4}))\.?\s+(?<rest>[A-Z].*)$'
      depthOffset: 0             # depth = offset + dotted parts: 4.2 is 2
      runIn: true                # "4.2 Rent. The Tenant shall ..." splits title from body
  bodyTitles: []                 # title blocks that are body text
  unnumberedTitles: HEADING      # or BODY
  admonitions: [NOTE, IMPORTANT] # default: all seven kinds
  noise: ['(?i)^confidential$']
  numbering:
    prefixSequence: false        # true: "6-4" may follow "6-3" or start chapter 7, nothing else
  pageLabels:                    # optional: labels such as "6-11" or "K-3" open chapters
    chapterKey: '^(?<key>\d{1,2}|[A-Z])-\d{1,4}$'
chunking:                        # read by the chunker
  targetTokens: 400
  maxTokens: 800
  overlapTokens: 0
  exclude: [NAVIGATION, DECORATIVE_IMAGES]   # also REFERENCES
  tableInlineMaxRows: 30
```

Named groups carry the parts of a heading: `number` (required except for TITLED), `parts` (sets the depth with `depthOffset`), `title`, and `rest` (run-in headings). Patterns are compiled with DOTALL. `ProfileParser` rejects unknown keys, invalid patterns, missing groups, and inconsistent settings, and reports every problem with its path (`structure.headings[1].pattern: needs a (?<number>...) group`).

### Storage

`gata_extraction_profiles` keeps every version: the YAML as submitted (`source`, comments included), the parsed YAML as JSONB (`definition`), and its SHA-256. Versions never change. Saving YAML under an existing name adds the next version, and saving identical YAML returns the existing version. Built-in profiles have no customer and are stored at startup by `BuiltinProfileSeeder`; a changed built-in file becomes a new version. Profiles created through the API belong to one customer and are offered only to that customer's projects.

### Which profile a run uses

A project lists its candidate profiles in `gata_project_extraction_profiles`, and a document can name its own profile in `gata_documents.extraction_profile_id`. Steps `reread_table_pages` (310), `extract_tables` (320) and `chunk` (400) each build the structure, and the first of them in the run's step list (310 for a PDF, 400 for a file without table steps) asks `ExtractionProfileResolver` for the profile and records it, so the tables and the chunks of a run come from one structure. The first rule that applies wins:

| Source | Rule | Why |
|---|---|---|
| `RUN` | The version already recorded on the run (`gata_ingestion_runs.extraction_profile_id`) | The later structure steps, and a resumed or repeated step, keep the rules after the choices below change |
| `DOCUMENT` | The document's own profile | A person overrules the score for one file; any profile visible to the customer, in the candidates or not |
| `PROJECT` | The project's only candidate | One candidate pins the project, so all its documents share one structure |
| `CANDIDATES` | The best-scoring of the project's candidates | People choose which profiles are reasonable; the score only chooses between them |
| `AUTO` | The best-scoring profile visible to the customer | A project without candidates |

Scored choices go to `generic` on a tie, because it assumes the least about a document. The step records the result on the run with `RunRepository.setExtractionProfile`. A document's profile therefore applies to its runs that have not recorded one. A refresh from the first structure step or earlier clears the recorded profile, so the profile is chosen again; a refresh from a later step keeps it. `GET /projects/{projectId}/extraction-profiles/rerun-suggestions` lists the completed documents whose next run would get another profile, with the step to refresh from (`claude/extraction-learning.md`, section 11).

Step `chunk` also records how well the profile fit the run (`extraction_score`, `extraction_agreement`), which the project's fit report reads (`claude/extraction-learning.md`, section 13).

A project has at most 10 candidates. Each candidate costs a structure build per document, and a project mixing more document families is better split.

### Scoring and recommendation

`ProfileScore` measures a built structure without a reference outline:

- `numberedShare`: share of text in or below a numbered section;
- `sequenceShare`: share of numbered headings that continue their previous sibling (4.2 after 4.1). It scales `numberedShare`, so text that only looks numbered ("6 Click OK", "1 Click OK") earns nothing;
- `largestShare`: share of text in the largest single section;
- `emptyShare`: share of headings with nothing under them;
- numbering out of sequence per 100 pages, as a penalty.

Score = 0.5 × numberedShare × sequenceShare + 0.25 × (1 − largestShare) + 0.25 × (1 − emptyShare) − penalty.

`GET /projects/{id}/extraction-profiles/recommendations` scores every profile the customer may use on up to 10 (at most 50) of the project's parsed documents, candidates or not, and ranks them by mean score. Each ranked profile shows whether it is one of the project's candidates. The notes flag a close call (margin under 0.05), a weak fit (best under 0.5), and a best profile that is not a candidate and so will not be used. It takes about half a second per document and profile.

| Volume | mil-std | generic |
|---|---|---|
| SG818-SZ-MMM-010 | 0.95 | 0.45 |
| SG818-SZ-MMM-020 | 0.92 | 0.44 |
| SG818-SZ-MMM-030 | 0.97 | 0.48 |
| SG818-SZ-MMM-031 | 0.96 | 0.25 |
| SG818-SZ-MMM-040 | 0.77 | 0.25 |
| SG818-SZ-MMM-051, -060, -061, -062 (foldouts) | 0.23–0.29 | 0.21–0.28 |
| SG818-SZ-MMM-070 (appendices) | 0.47 | 0.73 |
| SG818-SZ-MMM-080 (appendices) | 0.44 | 0.65 |
| WNR854T setup manual | 0.46 | 0.46 |

The score ranks how well a profile finds the lowest-level headings. It does not see whether the top levels are right: on the appendix volumes generic finds the vendor manuals' decimal headings but loses the AWE appendix grouping, and still scores higher. Foldout volumes are mostly drawings, and every profile scores low on them. A recommendation is therefore confirmed with `GET /documents/{id}/extraction-preview?profileId=...`, which returns the section outline, score, and diagnostics a profile produces for one document. Without `profileId`, the preview uses the profile the document's next run would get and names the rule that chose it in `source`.

## 4. Choosing profiles for a project

A **learning session** is the way to choose a project's profiles: it holds new uploads after parsing, groups them into document families, proposes for each family the best existing profile and profiles generated from the samples, and applies the ones a person accepts. `claude/extraction-learning.md` is the how-to.

The same choice can be made by hand with a hold point, when no session is open:

1. `PUT /projects/{id}/ingestion-settings` with `{"holdAfterStep": "parse_authored"}` (210, the last parsing step). A run copies the hold point when it is created (`gata_ingestion_runs.hold_after_step`), so the setting applies to documents uploaded from then on.
2. Upload 10 to 20 sample documents. The worker runs each to its hold point and does not claim the next step: a DONE run whose next step comes after `hold_after_step` waits. A PDF therefore waits after `parse_mineru` (200), an authored file after `parse_authored` (210), and an image, which has no parsing step, after `upload` (100).
3. `GET /projects/{id}/ingestion` shows how many documents are held, in progress, failed, and completed.
4. `GET /projects/{id}/extraction-profiles/recommendations`, then previews. If no profile fits, write one: download a close match from `GET /extraction-profiles/{id}/source`, edit it, check it with `POST /extraction-profiles/validate`, and save it with `POST /customers/{customerId}/extraction-profiles`.
5. `PUT /projects/{id}/ingestion-settings` with `{"holdAfterStep": null, "candidateProfileIds": ["..."]}`: one id to pin a profile, several to let extraction choose among them. The PUT replaces both settings. For a document that needs a different profile, `PUT /documents/{id}/extraction-profile` with `{"profileId": "..."}`; `DELETE` on the same path hands the choice back to the project.
6. `POST /projects/{id}/ingestion/release`. Every run of the project loses its hold point and continues at its next step; MinerU does not run again. With `?clearHold=false` the project keeps holding new uploads. `POST /runs/{id}/release` releases one run.

The view `v_gata_ingestion_details` shows `hold_after_step`, `is_held`, and `extraction_profile_id` per run.

## 5. Results on the sample set

Reading and building take under half a second per volume.

| Volume | Rules | Sections | Numbered | Admonitions | Tables | Incomplete tables | Pages without rows |
|---|---|---|---|---|---|---|---|
| SG818-SZ-MMM-010 | mil-std | 819 | 796 | 1,150 | 229 | 55 | 89 |
| SG818-SZ-MMM-020 | mil-std | 770 | 747 | 666 | 25 | 9 | 14 |
| SG818-SZ-MMM-030 | mil-std | 925 | 901 | 1,918 | 54 | 8 | 10 |
| SG818-SZ-MMM-031 | mil-std | 154 | 136 | 1,257 | 22 | 2 | 2 |
| SG818-SZ-MMM-040 | mil-std | 56 | 38 | 8 | 299 | 153 | 217 |
| SG818-SZ-MMM-051 | mil-std | 15 | 1 | 2 | 160 | 0 | 0 |
| SG818-SZ-MMM-060 | mil-std | 21 | 1 | 2 | 147 | 0 | 0 |
| SG818-SZ-MMM-061 | mil-std | 14 | 1 | 3 | 159 | 0 | 0 |
| SG818-SZ-MMM-062 | mil-std | 28 | 1 | 8 | 278 | 0 | 0 |
| SG818-SZ-MMM-070 | mil-std | 1,186 | 95 | 185 | 581 | 14 | 20 |
| SG818-SZ-MMM-080 | mil-std | 942 | 0 | 171 | 466 | 7 | 9 |
| WNR854T setup manual | mil-std | 52 | 0 | 10 | 5 | 0 | 0 |

Results with the mil-std profile on every volume.

## 6. Limits

- **Chunking** from `StructuredDocument.sections()` is described in `claude/chunking.md`; the re-reading of table pages without rows in `claude/table-reextraction.md`.
- **Appendix volumes** that bind in vendor manuals fit neither built-in profile. A profile combining mil-std with a decimal rule for title blocks (at least one dot, `depthOffset: 1`) keeps the appendix grouping and scores 0.49 and 0.54 on -070 and -080; a learning session on the appendix volumes proposes such a profile.
- **Bound-in vendor manuals** are flat lists of unnumbered headings under their AWE appendix. Their page headers name the manual ("MVI56-DFCM ... User Manual") and could add a level.
- **Run-in titles without a period** take the following sentence into the heading ("6-7.13.8 Upper Pin Block Assembly ... follow the procedures below").
- **OCR noise** is left in the text. Words split by a hyphen at a line end are rejoined by step `chunk` from the document's vocabulary and the project's decisions (`claude/chunk-quality.md`).
