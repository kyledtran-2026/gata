# Authored documents

GATA ingests Markdown, plain text, CSV, TSV, and Excel workbooks (xlsx, xls) without MinerU. Step `parse_authored` (210) converts the file into a content list in MinerU's `content_list_v2.json` format and stores it under the run's `text/` prefix. Every later step (`extract_tables` 320, `chunk` 400, `context_lines` 500, `questions` 600, `embed` 700) reads it the way it reads MinerU's. Word, PowerPoint, OpenDocument, RTF, EPUB, and HTML go through MinerU 4 in step `parse_mineru` (200) instead (`claude/mineru4-upgrade.md`).

JSON, XML, YAML, email, AsciiDoc and reStructuredText are not ingested: they are data rather than documents, or Java has no dependable parser for them.

## The contract

The content list is the boundary. Step `parse_authored` writes a list that `ContentListReader` reads unchanged, and element indexes are assigned only by the reader, so steps `extract_tables` and `chunk` agree on them.

`ContentList` carries an **origin**, set by `ContentLists` from the folder the file is found in, so the JSON format stays exactly MinerU's:

| Origin | Written by | Found under | Meaning |
|---|---|---|---|
| `MINERU` | step `parse_mineru` (200) | `r{n}/mineru/` | Title levels and boxes are MinerU's guesses; pages are real pages |
| `AUTHORED` | step `parse_authored` (210) | `r{n}/text/` | Title levels are the author's; no boxes; the whole file is page 0 |

Each rule below applies only when `ContentList.authored()` is true; MinerU documents are unaffected.

### Step lists

| Types | Steps | Why |
|---|---|---|
| md, markdown | 100, 210, 215, 320, 400, 500, 600, 700, 1000 | `extract_tables` stores Markdown tables |
| txt | 100, 210, 215, 400, 500, 600, 700, 1000 | No tables; column-aligned text stays preformatted |
| csv, tsv, xlsx, xls | 100, 210, 215, 320, 400, 500, 600, 700, 1000 | `extract_tables` stores and describes each sheet's table |

None has `describe_images` (300; no images) or `reread_table_pages` (310; no page images to read again). `check_language` (215) stops a file that has nothing in its project's language (`claude/chunk-quality.md`, *Project language*). The doc types are in `V1_10__seed_data.sql`, the step lists there and in `V1_28__check_language_step.sql`; the spreadsheet types accept the content types Tika reports (`text/csv`, `text/tab-separated-values`, `text/plain`, the spreadsheet types, `application/x-tika-ooxml`, `application/x-tika-msoffice`).

## Structure and tables

**Headings.** When an authored list has title blocks (Markdown), each title's level is its section depth, so `##` nests under `#`. The profile still says what kind of heading a title is: numbered (it keeps its number), a chapter, or an admonition label such as WARNING, which takes the paragraph after it. A title the profile would drop or call body text still opens a section, because the author wrote it as a heading. The page-label and numbering-sequence rules for MinerU headings do not apply.

**Paragraphs.** When the list has titles, no paragraph opens a section, even one that looks numbered ("2.3 Wiring is covered..."): the author chose not to make it a heading. When it has none (plain text), paragraphs are classified as MinerU's are, so numbered headings ("6-4.3 Removal") open sections. Authored paragraphs are never joined; the MinerU rule that joins a paragraph without an end mark to a following one in lower case repairs page breaks, and an authored file has none.

**Captions.** A line such as "Table 3 Seal kit" right before a table becomes its caption, as in a PDF, including a heading with that text.

**Tables.** Every authored table is `REAL_COMPLETE`, or `LAYOUT` when it has no cells; the title-block, figure, foldout, and form rules are not applied. Step `extract_tables` normalizes it with exactly one header row, its first (`ExtractedParts.build(..., headerRows = 1)`; MinerU tables pass `FIND_HEADER`). GFM guarantees one header row by its syntax, and step `parse_authored` checks it for sheets.

**Pages.** Authored documents are not paginated. `StructuredDocument.pageLabel` returns no label, so chunks and table rows never say "Page 1"; citations use the section path and, for tables, the row range. An uncaptioned table without pages is named by its section ("Table in Torque values").

Profile resolution needs nothing special: `ProfileEvaluation` scores an authored list like any other, and ties go to the built-in `generic`.

## Markdown

- Headings become titles at the author's level. Paragraphs drop inline markup and URLs but keep link and image text.
- A paragraph of only images is dropped, because the image files are not part of the upload.
- Lists are flattened with two spaces per nesting level. Ordered items keep their numbers, and a code block inside an item joins the item.
- Fenced and indented code keep their language. GFM tables, and a whole HTML `<table>` written into the file, become HTML tables.
- Block quotes are unwrapped. `> [!WARNING]` and `> **WARNING:** ...` become "WARNING: ...", which the profile reads as an admonition.
- A front-matter `title` becomes a level-1 title when the file does not open with `#`. Thematic breaks and other raw HTML are dropped.

## Plain text

- No headings are made; paragraphs go to the profile, as MinerU's do.
- Blank lines, form feeds, and rule lines (`=====`, `-----`) end paragraphs. Wrapped lines are joined, and a word split by a hyphen at the end of a line is mended.
- Paragraphs that are mostly column-aligned stay preformatted.
- Bullet runs become lists, with a lead-in line kept as a paragraph before them. A lone numbered line ("1. SCOPE") stays a paragraph, so the profile can take it as a heading.

## Encoding

A BOM decides first (UTF-8, UTF-16LE, UTF-16BE). Otherwise strict UTF-8 is tried, then Windows-1252. Line ends become LF. The charset used is in the step details.

## CSV, TSV, and workbooks

### Reading

**CSV and TSV.** The bytes are decoded as above. TSV splits on tabs. For CSV, an Excel `sep=;` first line decides the delimiter; otherwise it is the one of `, ; tab |` that gives the most lines the same column count, at least two, with ties to the comma. Parsing is RFC 4180 (Commons CSV), so quoted fields may hold line breaks. Cell kinds are inferred: "00123" is text (an identifier), "1,234.50" is a number.

**Workbooks.** Opened read-only from a temporary file through POI, which reads xlsx and xls.
- Values are rendered as Excel shows them, with `DataFormatter` (Locale.US): "00123", "2026-12-12", "12.5%".
- Formulas are not evaluated; the cached result is used.
- Hidden and very hidden sheets are skipped. Hidden rows and columns are kept, because a filter hides real data.
- A vertical merge is repeated down every row it covers, as `HtmlTable` does for a rowspan. A horizontal merge leaves the covered cells blank.

### Header rule (`SheetTables`)

A table's data is meaningless in a row chunk without its header, so every sheet must have one. The check can prove a row is not a header; it cannot prove one is.

1. Leading blank rows are skipped. Up to three single-cell rows directly above a wider row are **title rows**; joined, they become the table's caption, which every row chunk repeats.
2. The next row is the header. If it has a gap right of a filled cell (a merged group heading), and the row under it is short labels that fill every gap, the two rows become one header: "Torque / in-lb", "Torque / N·m".
3. The header is **rejected** when:
   - there is no data under it;
   - a column holds values but has no heading;
   - a heading is longer than 120 characters;
   - it looks like data: in the columns whose values are at least 80% numbers or dates, at least half of the headings are numbers or dates too.
4. A blank heading over a running number (0..n-1 or 1..n) is an exported index column, and is dropped.
5. When no column holds numbers or dates there is nothing to compare, so the header is accepted and the sheet is listed under `untyped` in the step details.

Reject messages name the cell: "row 1 looks like data, not a header: B1 (2024) is a number like the values below it".

### Sheets (`SheetContentList`)

- A sheet with all its cells in the first column, mostly longer than 60 characters, is a notes sheet: its cells become paragraphs.
- A sheet named other than `SheetN` gets a level-1 heading with its name. A CSV has no sheet name.
- A table's caption is its title rows, else the sheet name, else the file name without its extension.
- A rejected sheet is left out and listed under `skipped` with its reason. The step fails only when no sheet gives a table or text, and its message lists every sheet's reason. A CSV is one sheet, so a CSV without a usable header fails its run.

## Errors

The run fails on: a file over `gata.authored.max-bytes` (checked before reading), a missing source, an extension without a converter, a file with no text, more cells than `gata.authored.max-cells`, broken CSV quoting (the message gives Commons CSV's line), a file POI cannot read as a workbook, and a password-protected workbook (the message says to save it without a password). Any other object store error, and a temporary file that cannot be written, retry. A lost lease stops the step before anything is written.

## Settings

| Property | Variable | Default | Meaning |
|---|---|---|---|
| `gata.authored.max-bytes` | `AUTHORED_MAX_BYTES` | 50MB | Largest file step `parse_authored` reads; it is read into memory whole |
| `gata.authored.max-cells` | `AUTHORED_MAX_CELLS` | 1000000 | Most cells taken from one CSV or workbook |

Past these limits a spreadsheet is better queried through `gata_table_rows` than searched by vectors, which is a GATA-CHAT feature.

## Classes

| Package (under `net.peaxy.gata.intake`) | Class | Role |
|---|---|---|
| `mineru.content` | `ContentList.Origin` | MINERU or AUTHORED |
| `extraction.profile` | `ContentLists` | Loads the run's content list from `mineru/` or `text/` |
| `authored` | `AuthoredParseStepHandler` | Step `parse_authored` (210): dispatch on extension, write `<object name>_content_list_v2.json` under `text/`. Details: format, charset, blocks, and for sheets `sheets`, `tables`, `skipped`, `untyped` |
| | `Decoded` | Bytes to text |
| | `ContentListJson` | Block maps in `content_list_v2` shape |
| | `AuthoredProperties`, `AuthoredConfig` | `gata.authored.*` |
| `authored.text` | `MarkdownContentList` | commonmark-java syntax tree to blocks |
| | `PlainTextContentList` | Paragraphs, bullet runs, column-aligned text |
| `authored.sheet` | `SheetCell`, `SheetGrid` | A sheet as typed cells; row *i* is spreadsheet row *i* + 1 |
| | `SheetException` | Sealed: `TooLarge`, `Unreadable`, `Protected`; each fails the run |
| | `CsvCells`, `CsvGrid` | CSV and TSV |
| | `WorkbookGrids` | xlsx and xls |
| | `SheetTables` | The header rule |
| | `SheetContentList` | Sheets to blocks |

## Retrieval check

**Sample corpus** (`gata-intake/src/test/resources/authored-samples/`), content the evaluation set can point at:

| File | Exercises | Expected result |
|---|---|---|
| `hp-200-pump-service-notes.md` | Front matter, `#`/`##`/`###` nesting, a GFM table, a fenced column-aligned block | Sections `HP-200 Hydraulic Pump > 2 Installation > 2.1 Mounting`; one REAL_COMPLETE table with columns Parameter, Value, Unit |
| `return-filter-element-replacement.md` | Lists, numbered steps, WARNING and CAUTION block quotes | Admonitions classified by the generic profile |
| `reservoir-maintenance.txt` | Numbered headings ("6-4.3 Removal"), a bullet run after a lead-in, a column-aligned table | Sections from the numbers; the leak-limit table kept as preformatted text |
| `apu-parts-list.csv` | Excel CSV export; text part numbers with leading zeros ("004512") | One table captioned `apu-parts-list`; row chunks `PART NUMBER: 004512` |
| `apu-parts-list.xlsx` | Two title rows, numeric part numbers shown through number formats (`0`, `000000`), a price format, a hidden sheet, a notes sheet | Caption "APU HYDRAULIC PARTS LIST – Contract GS-2026-114" under a `Parts` heading; `Scratch` not read; `Notes` as paragraphs |
| `fitting-torques-eu.csv` | `sep=;`, decimal commas, `N·m` in the headings | One table; `Torque (N·m): 40,7` |
| `no-header.csv` | A sheet with no header | Run fails: `row 1 looks like data, not a header: A1 (1) is a number like the values below it; C1 (4250.00) ...` |

`tools/make_parts_workbook.py <out.xlsx>` (needs `openpyxl`) rebuilds the workbook. `gata-intake/src/test/resources/retrieval-eval/authored.yaml` asks 16 questions about the samples, grouped `md`, `txt`, `sheet`.

**Question groups.** A question may carry `group`. The evaluation report adds `groups` next to `summary`: per group, in the order groups first appear, the same settings and scores from the same ranks, with ungrouped questions as `(ungrouped)` last. Groups come from one retrieval per question, so authored groups and `pdf` are compared on one embedding space, instruction, and grid. `scripts/evaluate-search.ps1` adds a table per group (`hit@5 / MRR` per setting) and lists questions no setting found. To compare, give the PDF questions `group: pdf` and put both projects and both question sets in one set.

**Numeric codes.** `QueryCodes` counts a run of 5 or more digits as a code, so "What is part number 7552214?" finds the row even when the sheet's column is `PART NO.` and full text search, which ANDs every word, misses. Four digits or fewer are not codes, so years, quantities, and pressures are left out. This applies to PDF questions too (NSNs, drawing numbers).

**Reading the results.**
- `sheet` keyword recall: `sheet-numeric-part-number` and `sheet-sight-gage-part` should be rank 1 under `KEYWORD`. If not, check that the row chunk's text has the part number exactly as typed.
- `sheet` against `pdf`: row chunks carry their column names, so hybrid recall@5 on `sheet` should be at least that of `pdf`. The usual cause of a gap is the caption: a sheet named "Sheet1" with no title row is captioned with the file name. Ask for title rows or meaningful sheet names in the upload guidance rather than inventing captions.
- `md` and `txt` against `pdf`: authored text has no OCR or layout noise, so it should score at least as well; a lower score points to chunking. Look at the section paths of the top hits.
- Question weight: row chunks get no questions (the profile's `kinds` leave out TABLE_ROWS), so on `sheet` the question settings should equal weight 0 except through the description chunk.

## Known limits

- **Rejected sheets** are skipped while the rest of the workbook is ingested; failing the whole run instead is a one-line change in `SheetContentList`.
- **Untyped headers.** An all-text sheet's first row is accepted as its header and flagged. A per-document "no header" override can come if real files need it.
- **Year cross-tabs.** Numeric year headings over numeric data are rejected; storing the years as text fixes it.
