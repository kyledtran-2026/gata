# Table classification

How GATA sorts the table-like elements of a parsed document before extracting them, so each kind takes its own path. Package `local.kdt.gata.extraction.table`. It runs before chunking, on the same structure chunking uses.

## Categories

| Category | What it is | Path |
|---|---|---|
| `REAL_COMPLETE` | Data table with MinerU rows on every page | LLM description, then chunking from MinerU's HTML |
| `REAL_INCOMPLETE` | Data table with at least one page MinerU left without rows (`NOT_EXTRACTED` part) | Re-extract the missing pages first |
| `DRAWING` | Title block, revision block, parts list, or legend printed on a drawing | Attached to the drawing's figure (`figure` names it when it is on the same page); a parts list on a drawing is the key to its callouts |
| `LAYOUT` | One-row or one-column box MinerU read as a table, such as a boxed note | Treated as text |
| `IMAGE_TABLE` | Image block that step 25 described as a non-decorative `TABLE` | Whole table read from the image |

## Rules

`TableClassifier.classify(contentList, structuredDocument, imageHints, imagesDescribed)` takes the structure built with the run's profile (continuation pages already joined, captions read as titles already attached), the content list (figures and footers per page), and step 25's results. For each table the first rule that applies decides:

1. Three or more title-block terms (DWG NO, SHEET, SCALE, CAGE/CODE IDENT/FSCM, REV, DRAWN, CHECKED, APPROVED, TOLERANCES) in a table of at most 15 rows: `DRAWING`. One or two terms occur in ordinary tables (a revision table has REV and APPROVED).
2. A "Figure ..." caption: `DRAWING`.
3. A "Table ..." caption: a real table. The label is the document saying so, and it is what the text cites, so it outweighs every layout signal below.
4. Uncaptioned on a foldout page (label `FP-n` or `FO-n`): `DRAWING`.
5. Uncaptioned on a page whose footer names a figure: `DRAWING`.
6. Uncaptioned on a page where a non-decorative image or chart covers at least 15% of the page: `DRAWING`. Images step 25 called decorative or a table do not count.
7. Uncaptioned with one row or one column: `LAYOUT`.
8. Otherwise real: `REAL_INCOMPLETE` when a page has no rows, else `REAL_COMPLETE`.

Every candidate carries its `signals` (all facts the rules look at, including ones a higher rule overruled) and `reasons`, so wrong calls can be traced to a rule and the rules tuned. Without a finished step 25 the result notes that image tables are not counted.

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
