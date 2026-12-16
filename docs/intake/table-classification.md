# Table classification

How GATA sorts, normalizes, describes, and stores the table-like elements of a parsed document. Package `net.peaxy.gata.intake.extraction.table`. It runs as step 27, after image descriptions (25) and before chunking (30), on the same structure chunking uses.

## Categories

| Category | What it is | Path |
|---|---|---|
| `REAL_COMPLETE` | Data table with MinerU rows on every page | Normalized rows stored, chat-model description, then row chunks |
| `REAL_INCOMPLETE` | Data table with at least one page without rows: a `NOT_EXTRACTED` part, or a page MinerU rendered as an image (`IMAGE_ONLY` part) | Re-extract the missing pages first |
| `DRAWING` | Title block, revision block, parts list, legend, or screen printed as a figure | Attached to the drawing's figure (see Figure links) and chunked with the figure's description; a parts list on a drawing is the key to its callouts |
| `LAYOUT` | One-row or one-column box MinerU read as a table, such as a boxed note, or a form | Its text placed in the section like a paragraph |
| `IMAGE_TABLE` | Image block read as a table (see Images) that continues no real table | Whole table read from the image |

## Captions

The rules below depend on captions, so `StructureBuilder` first puts each caption on the block it belongs to. MinerU gets this wrong in five ways, all seen in the AWE manuals:

- **A figure caption inside a table's caption.** `table_caption` holds "Figure 1-44 Small MHS Door…" and "Table 1-12 MHS Door Configuration" as two lines, and the image above has none. Labels are found per caption line (span), because the joined text has no space before the second label ("…ActuatorTable 1-47"). The first Table line is the table's caption. A Figure line before it goes to the uncaptioned image or table above on the same page; with no such block it stays in the table's caption text. Without a Table line, the first Figure line is the caption ("LS2, FR 64 - 70" plus "Figure 1-26 … (Sheet 2 of 11)" is that figure's legend).
- **An image caption whose label is not on its first line.** `image_caption` holds "LS1, FR 59 - 64" and "Figure 1-26 Arrangement of Control Stations (Sheet 1 of 11)". Image and chart captions are split per line the same way as table captions, so the image is captioned "Figure 1-26 … (Sheet 1 of 11) LS1, FR 59 - 64".
- **The first line of a caption as a title or paragraph.** A title "Table 2-20 Typical HMI Touchscreen…: Platform" above a table captioned "Devices Screen - Continued". A caption line (title or paragraph, at most 250 characters, starting with a Table or Figure label) is taken as the caption of the table or figure that follows it on the same page, when that block has no labelled caption of its own; an unlabelled own caption is appended to it. This is also how continuation pages are named ("Table 1-69 … - Continued" as a paragraph above an uncaptioned table), so these lines are checked before the profile's title rules, which treat "… Continued" titles as running heads.
- **A figure caption below a table.** A paragraph "Figure 2-86 Door Manual Operation Component Identification (Sheet 1 of 2)" right after an uncaptioned table on the same page names that table: the table is the drawing, read as a grid. A line ending in a period is a sentence citing the figure and stays text.
- **A first page whose caption is out of reading order.** When an uncaptioned table is continued by a page captioned "Table 2-41 … - Continued", the table takes that name without the continuation words.

Continuation pages join the previous table when the caption says continued or repeats the label. For a figure the sheet must match too: "Figure 2-57 (Sheet 2 of 10)" and "(Sheet 3 of 10)" are separate drawings.

Page labels come from the printed page numbers. A chapter-page label that breaks a steady sequence is corrected from the pages around it (landscape pages print the number sideways and OCR drops digits: "1-20", "1-21" for 1-208 to 1-213). A short gap of unlabelled pages is numbered when the labels on both sides count exactly across it.

## Rules

`TableClassifier.classify(contentList, structuredDocument, imageHints, imagesDescribed)` takes the structure built with the run's profile (continuation pages joined, captions placed as above), the content list (figures and footers per page), and step 25's results (kind, decorative flag, and number of callouts per image). For each MinerU table the first rule that applies decides:

1. Three or more title-block terms (DWG NO, SHEET, SCALE, CAGE/CODE IDENT/FSCM, REV, DRAWN, CHECKED, APPROVED, TOLERANCES) in a table of at most 15 rows: `DRAWING`. One or two terms occur in ordinary tables (a revision table has REV and APPROVED).
2. A "Figure ..." caption: `DRAWING`.
3. A "Table ..." caption: a real table. The label is the document saying so, and it is what the text cites, so it outweighs every layout signal below.
4. Uncaptioned on a foldout page (label `FP-n` or `FO-n`): `DRAWING`.
5. Uncaptioned on a page whose footer names a figure: `DRAWING`.
6. Uncaptioned on a page where a non-decorative image or chart covers at least 15% of the page: `DRAWING`. Images step 25 called decorative, and images read as tables, do not count.
7. Uncaptioned with one row or one column: `LAYOUT`.
8. Uncaptioned with at least 4 numbered field labels in capitals ("1. PUBLICATION NUMBER"): `LAYOUT`, as a form.
9. Otherwise real: `REAL_INCOMPLETE` when a page has no rows, else `REAL_COMPLETE`.

Every candidate carries its `signals` (all facts the rules look at, including ones a higher rule overruled) and `reasons`, so wrong calls can be traced to a rule and the rules tuned. Without a finished step 25 the result notes that image tables are not counted.

## Images

The vision model picks `TABLE` for many images that are not tables: drawings with a legend, flowcharts of text boxes, block diagrams, screens showing a grid. So an image step 25 described as a non-decorative `TABLE` is read as a table only when:

- its caption, as the structure placed it, is a "Table ..." label, or
- it has no label and the model found no callouts.

A "Figure ..." label keeps it a figure, as in rules 2 and 3: the label is the document's own word. Callouts mark a drawing, because a table has none. A figure kept this way is a drawing for rule 6 and for figure links.

An image whose Table label repeats that of a real table ending at most 2 pages before it is a page of that table MinerU rendered as an image ("Table 2-38 … - Continued" on 2-145 after Table 2-38 on 2-144). It joins the nearest such table as an `IMAGE_ONLY` part, whatever kind step 25 gave it, and the table becomes `REAL_INCOMPLETE`. Any other image read as a table is `IMAGE_TABLE`.

## Figure links

A `DRAWING` table's `figure` is the largest drawing on its page (rules 1, 2, 4, 5, and 6 look there). When the page has none and the table has a Figure label, it is the image with the same label and sheet nearest to the table, at most 3 pages away: a legend or callout key is often printed on the page after its drawing. The sheet must match, because "Figure 2-57 (Sheet 1 of 10)" and "(Sheet 3 of 10)" are different drawings, and the distance keeps a number reused across appendices ("Figure 1") from linking far away. Decorative images and images read as tables are never linked. The reason list says when a figure was found by label.

## Step 27: storage and description

`TableExtractionStepHandler` builds the structure with the run's profile (and records the profile on the run, so step 30 builds the same one), classifies, normalizes each table with `TableNormalizer`, and writes:

- `gata_tables`: one row per table (all categories), keyed by run and the first part's element index. It holds the label ("Table 7-83"), caption, section path, pages, columns, header rows, normalizer issues, `reliable`, and the description.
- `gata_table_rows`: the normalized data rows, cells as a JSON array in column order, with the page of each row.

Only `REAL_COMPLETE` tables with rows and a readable header are described. Every other table is stored with `description_status = SKIPPED` and a `skip_reason`: `NOT_A_DATA_TABLE` (drawing, layout, image table), `INCOMPLETE`, `NO_ROWS`, or `HEADER_COLLAPSED`.

**Collapsed headers.** MinerU sometimes prints a whole header into one cell ("ELEV HATCH TYPE LOCATIONLS1IN TRUNK 4THDKLS2IN TRUNK ..."), and then misreads the cells under it too. `TableNormalizer` reports a cell longer than 120 characters in a header row that names columns, or in a spanning title row, as a `CollapsedHeader` issue; real headings are at most about 60. A first row identifying the subject (a PLC module's slot, part numbers, and description, as in Tables 3-5 to 3-31) is not checked, because its description is data. A header row below the first may not hold a cell longer than 60 characters, and a row of one spanning text ends the header unless labels follow it, so a group row and its descriptions ("JOG/DISPATCH" in Table 2-22) stay data instead of growing the header. The table is stored with `reliable = false`, which marks it for re-extraction, and a real table with a collapsed header is not described (`HEADER_COLLAPSED`). In SG818-SZ-MMM-010 this applies to the hatch and door usage tables on 2-325, 2-327, and 2-329.

`TableDescriber` sends the chat model the caption, section, pages, column names, the true row count, and the first `max-prompt-rows` rows (cells cut at `max-cell-chars`). It returns `kind`, `title`, `purpose`, `summary`, a meaning for each column, and `keyTerms`. Calls go through one fair semaphore of `gata.extraction.table.max-concurrent-calls` permits per instance.

Tables and rows are rewritten on every attempt. A description is kept when the table's `content_sha256` (caption, section path, columns, rows) is unchanged and it was `DESCRIBED`; new, changed, `PENDING`, and `FAILED` tables are described again. A chat server that is down stops the step with Retry; an unusable answer for one table is stored as `FAILED` and the step continues.

## Row chunks

`TableRowSerializer` turns a stored table into chunks for step 30: one chunk with the description (name, section, pages, purpose and summary, column meanings, row count) and row chunks of at most `chunk-max-chars`. Each row chunk starts with the table's name, row range ("rows 9-16 of 213"), section, and pages, and each row is written as `COLUMN: value` pairs with empty cells left out, so a chunk found on its own still says what every value is. Rows are never split; a row longer than the limit is a chunk of its own.

## Drawing and layout chunks

`DrawingTableSerializer` turns a stored `DRAWING` table into chunks for step 30. A legend or callout key answers questions only next to its drawing, so the first chunk holds the table's name, section, and pages, the linked figure's title, description, and callouts from step 25, the column names, and the row count. No model describes a drawing table; the figure's description is the one it has. The content follows as rows, written by `TableRowSerializer`, for a legend, callout key, or fault history. A screen read as a grid, where fewer than 40% of at least 30 filled cells differ (the actuator states of Figure 2-57), is written instead as each column's distinct values, one line per column, so twenty near-identical row chunks do not crowd search results. A table with a collapsed header gets the first chunk only, saying its rows are unreadable.

`LayoutText` turns a stored `LAYOUT` table into plain text for step 30 to place in its section like a paragraph: one line per printed row, header rows first, each line holding the row's filled cells once, separated by " | ", because MinerU repeats merged cells. A line equal to the one before is dropped. A form keeps its field names ("1. PUBLICATION NUMBER | 2. VOL/PART"), which is what a person searching for the form types.

## Probes

For pages that need extraction (missing parts of `REAL_INCOMPLETE` tables and `IMAGE_TABLE` images), `?probe=true` adds a `PartProbe`:

- **Text layer** (`PdfTextLayerProbe`, PDFBox): characters of the source PDF inside the table's box. `NATIVE` (visible text, readable by position with no model), `OCR` (mostly rendering mode 3, invisible text over a scan), `NONE` (fewer than 10 characters: vision only), `UNKNOWN` (not a PDF). MinerU's 0..1000 box is scaled to the crop box as displayed, with /Rotate applied, which is the space PDFBox reports glyph positions in.
- **Orientation** (`OrientationProbe`, pure Java2D) on MinerU's table image: `HORIZONTAL` (upright or upside down), `VERTICAL` (turned 90° or 270°), `UNKNOWN`. Ruling lines are removed and each glyph blob votes. A blob much longer than a typical glyph is merged text and votes for its own direction; any other blob votes for the side of its nearest neighbour, measured edge to edge between blobs overlapping on the other axis. Ink profiles do not work on parts lists, because same-format rows line characters up in columns. Tests cover a ruled 30-row parts list upright, turned, and as a poor scan (45% resolution, blurred, speckled). It cannot tell 0° from 180°; that needs text recognition.

## Endpoints

- `GET /api/v1/documents/{id}/table-classification[?probe=true]`: every candidate with category, reasons, signals, parts (page label, box, image path, status, probe), and the totals.
- `GET /api/v1/projects/{id}/table-classification[?sample=10&probe=true]`: totals per document and for the sample (default 10, at most 50), like the profile recommendation.

Totals list every category, text layer, and orientation with 0 when absent, so documents compare column by column. Probing downloads the source PDF once per document and is off by default. Nothing is stored.

## Open points

- The foldout label pattern and the title-block terms are fixed in code; if other document families need different ones they belong in the extraction profile.
- An uncaptioned real table sharing a page with a large figure is classified `DRAWING` (rule 6). Review the sample results for this before relying on it.
- Uncaptioned tables that remain `REAL_COMPLETE` in SG818-SZ-MMM-010 (a 15-row table above Figure 2-87 on page 2-333, a NAVSEA form on the last page) need a look once descriptions run; the description model can flag a table that is not data.
- On four sheets of Figure 1-26 (2, 3, 4, 6) MinerU output only the legend, as a table, and no image of the drawing. Those `DRAWING` tables have no figure to link to; the drawing can only be recovered by rendering the page region from the source PDF.
- Tables with a collapsed header are flagged (`reliable = false`, `CollapsedHeader`) but re-extraction does not yet pick them up; it reads only parts without rows. When it does, it takes unreliable `REAL_*` and `DRAWING` tables only: the form bound into the back of SG818-SZ-MMM-010 is `LAYOUT` with a long instruction line in its header, which the check also reports.
- `REAL_COMPLETE` tables with a `ColumnMismatch` (nine in SG818-SZ-MMM-010) are unreliable but still described from the rows that do match; whether re-extraction should replace them first is open. An image of such a table with a Figure label stays a figure, and its content is only in the image description; element 5015 on 2-331 of SG818-SZ-MMM-010 ("Usage Per Location Table") is probably one, to be confirmed on the page.
