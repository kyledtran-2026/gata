# Chunk images

Which images come with a chunk when it is retrieved, and how GATA-IN serves them. The view `gata_chunk_images` (in `R__views.sql`) is the one definition: search results read it, and the release export reads it, so a search in GATA-IN shows the pictures GATA-CHAT will show.

## Links

A chunk reaches an image through the MinerU element index within its run: `gata_images` is keyed by `(ingestion_run_id, element_index)`.

| `via` | Rank | How | Example |
|---|---|---|---|
| `DESCRIBES` | 1 | A `FIGURE` chunk's own element. Its text is the figure's caption and its description from step `describe_images` (300) | "Figure 3-5 Pump Pressure Test Connections / Pressure test. A gauge on the pump outlet manifold." |
| `CONTAINS` | 2 | An image element in the chunk's `element_indexes`: the figure's caption is in the text, or the chunk holds rows of a table read from an image | "Connect the gauge as shown. Figure 3-5 …" |
| `DRAWING` | 2 | A `DRAWING` chunk: its table's `gata_tables.figure_element_index` | Title block or parts list of a foldout |
| `REFERENCES` | 3 | A `FIGURE` row of `gata_chunk_references` with a `target_element_index`: the text names a figure of the same document | "… as shown in Figure 6-2, Sheet 3." |

An image reached more than one way appears once per chunk, at its strongest link. A chunk's images are ordered by rank, then by element index (document order).

Left out: images step `describe_images` skipped (`SKIPPED`, for example `TOO_SMALL`) and images it judged decorative. `FAILED` images are kept: the picture is still worth showing without a description.

**Packing.** A TEXT chunk carries the element indexes of every unit packed into it. When a long group is split into several chunks, each part carries the group's elements, so each part brings the group's figures.

**Not linked.** An uncaptioned figure with no text in the flow is reached only through its `FIGURE` chunk. A figure of another document ("Figure FO-45 in SG818-SZ-MMM-040") is not resolved, because figure references resolve within the chunk's own document.

## Search

`POST /api/v1/search` returns each hit's images in `images`:

```json
{
  "imageId": "0194…",
  "via": "CONTAINS",
  "elementIndex": 212,
  "pageIdx": 41,
  "caption": "Figure 3-5 Pump Pressure Test Connections",
  "title": "Pressure test",
  "kind": "DIAGRAM",
  "width": 1240,
  "height": 880,
  "href": "/api/v1/images/0194…"
}
```

The list is empty for a chunk without images. A client shows `DESCRIBES`, `CONTAINS` and `DRAWING` images with the passage, and `REFERENCES` images as related. Images are read once, for the final hits only (`ChunkSearchRepository.images`): the chunk filter reaches every branch of the view as a primary-key lookup.

## Image files

`GET /api/v1/images/{id}` streams the image file from the object store, with the content type from its extension. The object key never leaves the server. The response carries an ETag made from the row's id and last update, with `Cache-Control: no-cache, private`. A client revalidates with `If-None-Match` and gets 304 while the file is unchanged, and the new file when a refresh of the run replaces it. A missing row or a missing file is a 404 problem detail.

The endpoint takes the API key like every `/api/**` endpoint, so a browser client fetches the file with the key header and shows it from a blob URL, not from a bare `<img src>`.

## Release export

The release build (`ReleaseBuilder`) reads `gata_chunk_images` for the chunks it releases and writes, as `claude/release-format.md` section 6 specifies:

- `data/chunk-images.ndjson`: one line per chunk and image, with `chunkId`, `imageId`, `via`, and `position` (strongest link first, then document order, as search shows them).
- `data/images.ndjson`: each image once, with its description, caption, title, kind, page, size, and its file under `files/images/` named by the SHA-256 of its bytes, so a picture repeated on many pages is stored once. Images larger than `gata.release.max-edge` are scaled down.

GATA-CHAT looks up a hit's images by chunk id and needs no element indexes, runs, or reference rows. Images link to chunks, not documents: a hit brings its own figures, not every figure of its page or document.
