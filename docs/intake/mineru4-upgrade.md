# MinerU 4

GATA parses documents with MinerU 4.4.5 through its Tasks API, and reads MinerU's `structured_content.json` from the result archive.

## 1. What MinerU 4 parses

| Input | How | Step list |
|---|---|---|
| pdf, png, jpg, jpeg | At the server's tier (flash, basic, standard, advanced) | unchanged |
| doc, docx, ppt, pptx, odt, odp, rtf, epub, html, htm | Natively, at the flash tier, whatever tier is requested | 100, 200, 300, 310, 320, 400, 500, 600, 700, 1000 |
| md, markdown, txt, csv, tsv, xlsx, xls | GATA's step `parse_authored` (210), not MinerU: the sheet header rule and typed cells are GATA's | unchanged |

Office files are parsed natively; there is no Office-to-PDF conversion step.

## 2. Step `parse_mineru` (200)

1. `POST /v1/tasks` with a JSON manifest: one file (name and byte count), the tier, `ocr_mode`, and `output_formats: ["default"]`.
2. `PUT` the bytes to the returned upload URL, streamed with an exact Content-Length. If the upload fails, the task is cancelled. The task id is stored on the run only after the upload, so a resumed run always polls a task that has its file.
3. Poll `GET /v1/tasks/{id}` until the file is `completed`, `failed`, or `canceled`.
4. Download the file's `result_url`: a ZIP of `markdown.md`, `middle_json.json`, `structured_content.json`, and `images/`. It is stored and unpacked under the run's `mineru/` prefix. A ZIP without `structured_content.json` fails the step.

**Reported URLs.** MinerU builds upload and result URLs from its own listening address (`0.0.0.0` or a container name in Docker). GATA keeps the path from `/v1/` on, with its query, and puts it under the configured base URL. A proxy prefix in the base is kept.

**Errors.**

| Case | Result |
|---|---|
| MinerU down, timeout, HTTP 5xx or 429 | Retry |
| Unknown task (HTTP 404), result gone (HTTP 404 or 410), task past `task-timeout` | Task forgotten; the next attempt submits again |
| File `failed` or `canceled` | Run fails with MinerU's `code: message` |
| HTTP 400 on submit, for example a tier the server does not offer | Run fails with MinerU's response |

**Step details** record `tier` (the tier that actually parsed the file), `mineruVersion`, `parseMs`, `zipBytes`, `files`, and `images`.

## 3. Reading `structured_content.json`

`ContentLists` loads a run's content list for every later step (`describe_images` 300, `reread_table_pages` 310 and `extract_tables` 320, `chunk` 400):

| Under the run prefix | Read by | Origin |
|---|---|---|
| `mineru/structured_content.json` (MinerU 4) | `StructuredContentReader` | MINERU |
| `mineru/<name>_content_list_v2.json` (runs parsed by MinerU 3) | `ContentListReader` | MINERU |
| `text/<name>_content_list_v2.json` (step `parse_authored`) | `ContentListReader` | AUTHORED |

All three give the same `ContentList` and `Block` records, so nothing after the loader depends on the MinerU version. Step `describe_images` reads the run's images from that same `ContentList`, so images, tables, and chunks number blocks the same way.

**Format.** `{"pages": [{"page_idx", "blocks": [...]}], "metadata": {"producer": {"version"}}}`. Each block has a `type`, an optional `bbox` on a 0–1 scale, and its `content` as Markdown.

| Structured Content | GATA block | Conversion |
|---|---|---|
| `doc_title`, `paragraph_title` (with `level`) | Title | Inline Markdown to text (`InlineMarkdown`) |
| `text`, `ref_text` | Paragraph | Inline Markdown |
| `list` (`sub_type: ref_text` for a bibliography) | ListBlock | One item per marker line; nested items flattened; markers kept ("1. ...", "- ...") |
| `index` | IndexBlock | One entry per line |
| `table` | Table | A pipe table becomes HTML, header row in `<th>`. HTML (merged cells) passes through. A picture reference or nothing gives no HTML, as for a MinerU table without rows. |
| `image`, `chart` | Image, Chart | `image_source` is the path inside the ZIP |
| `equation` | Equation | `$$` delimiters removed |
| `code` | Code | Fence and language read |
| `header`, `footer`, `page_number`, `aside_text`, `page_footnote` | PageFurniture | Inline Markdown |
| anything else | Unknown | Text kept |

Captions and footnotes stay one span per entry, so the structure layer finds "Table 7-8" labels line by line as before. Boxes are scaled ×1000 to the 0–1000 page scale the layout rules use. Element indexes count blocks in file order across pages.

**Inline Markdown.** MinerU escapes every literal Markdown character in text (`part\_no`, `\$4.50`, `\- leading dash`), so the rules are exact:
- a backslash before punctuation is dropped;
- unescaped `*`, `_`, and `~` are emphasis and are removed (a Word heading's bold run arrives as `**HP-200 Hydraulic Pump**`);
- an unescaped `$...$` is an inline formula, kept as LaTeX;
- a backtick pair is literal code;
- `[text](url)` keeps its text, and an inline image is dropped;
- `&amp;` before an entity name becomes `&`.

In a table cell only the pipe is escaped.

**Compared with `content_list_v2.json`.** The same MinerU 4.4.5 results were read both ways: a Word file, a deck, a PDF, two HTML pages, a Word table with merged cells, and a Word file full of Markdown characters. Of 47 blocks, 45 read identically. The other two are pipe tables whose header row is `<th>` here and `<td>` in MinerU's own Word HTML; `HtmlTable` reads both alike. Structured Content and the content lists list the same blocks in the same order, so element indexes match.

## 4. Pages and layout

| Source | Pages | Boxes | Effect |
|---|---|---|---|
| PDF, image | real pages | yes | As before |
| pptx, odp, ppt | one per slide | no | Page labels are slide numbers |
| docx, odt, rtf, epub, html | one page for the whole file | no | No page labels (`StructureBuilder.paginated`) |

A document parsed by MinerU counts as paginated when its content list has more than one page or any block with a box. Images without a box are always described by step `describe_images`, never compared as icons.

Native-parse details seen with MinerU 4.4.5:
- Word heading styles become titles one level deeper than the style: Heading 1 is level 2. Section nesting is unaffected.
- PowerPoint speaker notes come through as `page_footnote` blocks, which GATA keeps as body text, so they are searchable.
- HTML navigation and footer text (`<nav>`, `<footer>`) is kept as paragraphs.

## 5. Classes and settings

Packages under `net.peaxy.gata.intake`:

| Package | Classes | What |
|---|---|---|
| `mineru` | `MineruService`, `MineruApi`, `MineruProperties`, `MineruTaskStatus` | Tasks API client: submit, upload, poll, download; wire records, URL rebasing, error text; file states |
| `mineru.content` | `StructuredContentReader`, `InlineMarkdown`, `MarkdownBlocks` | The reader |
| `extraction.profile` | `ContentLists` | Structured Content first, then `content_list_v2.json` |
| `extraction.structure` | `StructureBuilder.paginated(ContentList)` | Whether page labels apply |
| `ingestion.step` | `ParseStepHandler` | Step `parse_mineru` (200); requires `structured_content.json` |
| `enrichment.image` | `ImageDescriptionStepHandler`, `ImageContexts` | Images from the run's `ContentList`; section paths and nearby text for step `describe_images` (300) |

The document types and step lists are in `V1_10__seed_data.sql`.

| Property | Variable | Default |
|---|---|---|
| `gata.mineru.parse-options.tier` | `MINERU_REQUEST_TIER` | empty: the server picks standard, then basic, then flash |
| `gata.mineru.parse-options.ocr-mode` | — | `auto` |
| compose: server `--tier` | `MINERU_TIER` | `standard` |
| compose: image | `MINERU_IMAGE` | `mineru:4.4.5` |

## 6. Server

The image is built with the models for the tier it serves and tagged `mineru:4.4.5`; `mineru-kit models verify --tier standard` reports every repository ok. `docker compose -f deploy/compose.yaml --profile mineru up -d` starts it, and `GET /v1/health` reports the version.

## 7. PDF behavior

- **Table continuations.** MinerU 4 marks a table that continues onto the next page (`continues_prev`) instead of merging it; its merging needs LLM-aided post-processing, which is off. GATA joins the pages itself, so a multi-page table is one row in `gata_tables`.
- **Page labels** come from `footer` blocks ("6-11", not "Page 12").
- **GPU memory.** At `standard` the API server starts its own vLLM engine for the 1.2B VLM. On a card over 8 GB it asks for about 6 GB, plus the small models, so its share is set with the other model servers on the same GPU in mind.
