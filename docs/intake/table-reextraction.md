# Table re-extraction

How GATA reads table pages again that MinerU left without rows, rendered as images, or read unreliably. Package `net.peaxy.gata.intake.extraction.table`. It runs as step 310, after image descriptions (300) and before table extraction (320), and stores one grid per page in `gata_table_extractions`. Step 320 puts those grids into their tables before normalizing and describing them.

## What is read

`ReextractionTargets.select` takes step 320's classification and the normalized MinerU grids, and picks pages:

| Reason | Pages | Column names given to the model |
|---|---|---|
| `MISSING_ROWS` | Pages of a `REAL_INCOMPLETE` table without MinerU rows: `NOT_EXTRACTED` parts, and `IMAGE_ONLY` parts (a Table-labelled image the classifier joined to the table) | The table's columns from MinerU, when the rest of the table is reliable |
| `IMAGE_TABLE` | The one image of an `IMAGE_TABLE` | None: the image's own header names them |
| `UNRELIABLE` | Every page of a `REAL_*` or `DRAWING` table whose MinerU grid has a `ColumnMismatch` or `CollapsedHeader` issue | For a `ColumnMismatch` only, the table's columns from MinerU, on every page including the first: the first page's header is the width the mismatch is measured against. For a collapsed header none; the first page is read first and its header goes with the pages after it |

An unreliable table is read whole, not only its bad pages: a re-read page next to MinerU's pages can split columns differently, so the table is used only when the re-read pages make a reliable table on their own. `LAYOUT` tables are never read: a form's long instruction line looks like a collapsed header and is not a problem. Pages without an image path, or with one that could leave the run's MinerU prefix, are left out.

## Reading a page

`TableImageReader` sends the page's image to the vision model with a JSON schema of `rows`: an array of rows, each an array of cell strings (at most 150 rows, 30 columns, 300 characters a cell).

**Same grid as MinerU.** The prompt asks for the page as MinerU's HTML gives it: header rows included as printed, a cell spanning rows repeated in each row, a cell spanning columns in its first column with the others empty, an empty cell as `""`, an unreadable cell as `[illegible]`. Step 320 can then treat a re-read page as a MinerU page, and `TableNormalizer` does the same repairs on it: header reprints and "continued" banners dropped, rows cut by the page break joined, merged cells carried down.

**Known columns.** A page given column names (a page of a table whose MinerU header is readable) gets "This page is part of a table with N columns: A | B | C … exactly N cells in every row" in the prompt, and a schema whose rows have exactly N cells (`minItems` = `maxItems` = N), which the server enforces while generating. Without the names the model splits columns from that page alone, and a page whose first column is empty comes back a column short. Without the fixed width, a page that prints more values side by side than the first page comes back wider and is rejected: the HMI controls and indicators tables (Tables 2-12 to 2-41 of SG818-SZ-MMM-010) print one image per display variation, three on one page and seven on the next. The prompt says where such values go: all in the one column they belong to, separated by " / ". The fixed width also ends a repetition loop at a row's last cell instead of at max-tokens.

**Checks** (`TableImageReader.tidy`). On a page whose own header names the columns the schema cannot make rows the same length, so the grid is checked after the call:

- Cells are stripped and their whitespace collapsed; empty rows are dropped.
- The width is the table's column count for a continuation page, else the row length the model wrote most often.
- A row with text beyond the width rejects the page. Empty cells beyond it are dropped.
- Fewer than 80% of the rows at full width rejects the page. Rows the model wrote at full width count as full even when their last cells are empty. Short rows are filled with empty cells on the right, because models drop trailing empty cells, and counted in `padded_rows`.
- More than 20% of the filled cells `[illegible]` rejects the page.

A cut-off output or a rejected grid is tried once more with a new seed and a temperature of at least 0.7; the second result is final. A rejected page is stored as `FAILED` with the reason.

**Orientation.** `OrientationProbe` on the image tells upright from sideways but not which way. A sideways image is turned 90° clockwise and sent as PNG; when that page fails it is read turned 270°. The rotation used is stored. An upright image is sent as MinerU stored it.

**Concurrency.** Every vision call in the instance, image descriptions included, goes through `VisionCallLimiter`: one fair semaphore of `gata.llm.vision.max-concurrent-calls` permits (`VISION_CONCURRENCY`), so the vision server never sees more requests than it serves in parallel, however many runs are in steps 300 and 310. A table's pages are read in order on one virtual thread; tables run in parallel.

**Output limit.** `gata.extraction.table.reextraction.max-tokens` (8,192). A 50-row, 7-column parts-list page is about 2,500 tokens of JSON.

## Step 310

`TableReextractionStepHandler` loads the content list, records the run's extraction profile (the first step to build the structure), builds the structure, classifies, normalizes every MinerU table, selects the targets, and reads them. It deletes stored pages no longer selected.

A stored page is kept while its image key is the same and it was `READ`, unless the run's refresh marks it outdated (another vision model or prompt version, or read before the refresh). `FAILED` pages are read again on every attempt.

Progress counts pages to read in the attempt (`gata_step_progress`), each named like "Table 7-8 Platform Parts, page 7-215".

**Errors.** A missing or unreadable content list fails the step; for document types where step 310 is optional the step is then SKIPPED and the run goes on (`claude/step-outcomes.md`). A vision server that is down or an object store error stops it with Retry; finished pages are kept, and the error names the page it stopped on. A page that cannot be read (image missing, unusable answer, a call that timed out) is stored as `FAILED` and the step continues; `gata.llm.items.max-consecutive-timeouts` pages in a row timing out stop it with Retry instead.

**Failed calls** are kept in `gata_llm_failures` under the page's own element (`element:<index>`, item type `TABLE_PAGE`), cleared when the page is read. An upright page is recorded with its image's object key, so the failure API can send the request again; a page sent turned is a PNG made in memory, which no stored object holds, so its image is recorded without a key and the request comes back with the placeholder.

**Result.** The step reports its pages as items: total, read, failed. With failed pages its result is PARTIAL, and a refresh in FAILED mode with `onlyGaps=true` reads only those pages again.

Runs created before step 310 existed get it when they are refreshed: a refresh gives the run its document type's current step list.

## gata_table_extractions

One row per page, keyed by run and the page block's element index. `table_element_index` is the table's key in `gata_tables`. It holds the reason, the method (`VISION`; `TEXT_LAYER` is reserved for reading the source PDF's characters by position), the image key and rotation, the status, the grid in `cells`, its row and column counts, illegible and padded cell counts, and the model, prompt version, build, time, and tokens of the read.

Which pages of a stored table were re-read:

```sql
SELECT t.label, t.page_labels, e.page_idx, e.reason, e.status, e.row_count, e.error
FROM gata_tables t
JOIN gata_table_extractions e
  ON e.ingestion_run_id = t.ingestion_run_id AND e.table_element_index = t.element_index
WHERE t.ingestion_run_id = :runId
ORDER BY t.element_index, e.page_idx;
```

## Step 320 with re-read pages

`ExtractedParts.build` makes the table step 320 normalizes:

1. **Filled.** Every page without MinerU rows takes its `READ` grid as an `EXTRACTED` part. An image table is built from its image's grid. A page without one stays `NOT_EXTRACTED`, and the table is not complete.
2. **Replaced.** When the filled table is unreliable, it is not a `LAYOUT`, and every page was re-read, the table is built from the re-read grids alone. It replaces the filled table when it is reliable and has rows, at least half as many as the filled table. Otherwise the filled table stands with MinerU's rows and issues. The row count matters because a table without rows has no issues: without it, a re-read that came out empty would replace a table that has its rows, only marked unreliable.

The category stays as classified. A `REAL_COMPLETE`, `REAL_INCOMPLETE`, or `IMAGE_TABLE` table is described when every page has rows and the header is readable. One with a page still without rows is skipped as `INCOMPLETE`; one whose header stays collapsed as `HEADER_COLLAPSED`. `DRAWING` and `LAYOUT` are skipped as `NOT_A_DATA_TABLE`; a re-read drawing table's rows still go to its chunks through `DrawingTableSerializer`. Re-read rows change the content hash, so the table is described again.

## Open points

- **Text layer.** Pages whose probe says `NATIVE` could be read from the source PDF by position with PDFBox, with no model and no OCR errors. Which method fits is decided once the project's probe totals show how many pages are `NATIVE`, `OCR`, and `NONE`.
- **Tall pages.** A page with more rows than one answer holds should be split into bands at whitespace between rows, each sent with the header band above it, and the rows joined.
- **Resolution.** MinerU's table crops are read as stored. Small print may need the page region rendered from the source PDF at a higher resolution.
- **Probe preview.** The classification endpoint's `?probe=true` probes missing parts and image tables, not the pages of unreliable tables that step 310 also reads.
- **Collapsed headers on variable-width tables.** A first page read without column names takes its width from the rows the model wrote most often, so a table with a collapsed header whose rows also vary in width may still be rejected.
