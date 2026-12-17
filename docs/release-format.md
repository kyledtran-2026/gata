# GATA release format

The contract between GATA-IN and GATA-CHAT. GATA-IN builds a **release**: a signed, versioned snapshot of one project that GATA-CHAT loads into its own store. GATA-CHAT returns what its users thought of the answers in a **feedback bundle**. Both are zip packages described here independently of any language or database; `net.peaxy.gata.core.release` is the reference implementation, and the JSON Schemas under `gata-core/src/main/resources/net/peaxy/gata/core/release/schema/` are normative. Packages move either as sideloaded files or through the sync API of section 9; the package is the same either way.

## 1. Terms

| Term | Meaning |
|---|---|
| Release | One project's documents, chunks, questions, vectors, images and source files at one moment, in one embedding space |
| Sequence | Release number per project, from 1, never reused |
| Release name | `<customer object_name>/<project object_name>/r<sequence>`, for example `acme-1a2b3c4d/manuals-5e6f7a8b/r14` |
| Release id | UUIDv7; the key every machine uses |
| Channel | `QA`, `VALIDATION` or `PRODUCTION`: who may load the release |
| Complete | True when every document of the project that is `ACTIVE` is in the release |
| Package | The release as one zip file |
| Sync key | A secret issued per project that lets a GATA-CHAT install fetch that project's published releases and send its feedback |

## 2. What goes into a release

A document is **included** when it is `ACTIVE`, its active run is completed, and `gata_run_embeddings` shows the run embedded in the release's space with every chunk and question vector present.

A document that does not qualify is **excluded** and listed in the manifest with its reason: `NO_ACTIVE_RUN` (no run has completed), `NOT_EMBEDDED` (the active run lacks content vectors in the release's space) or `QUESTIONS_MISSING` (its questions are not all embedded). What that does to the release depends on `gata_documents.release_required` (default true):

- A required document excluded: the build fails, naming the documents.
- Only non-required documents excluded: the build succeeds with `complete: false`.

A release with `complete: false` cannot be built for the `PRODUCTION` channel.

Retired documents and their children are never included. Raw source metadata (`source_metadata`) is never included.

## 3. Package

File name: `<customer object_name>.<project object_name>.r<sequence>.gata.zip`.

```
manifest.json                         the release description and the hash of every other entry
manifest.sig                          optional detached signature over manifest.json
data/project.json
data/documents.ndjson
data/sections.ndjson
data/chunks.ndjson
data/questions.ndjson
data/images.ndjson
data/chunk-images.ndjson
data/evaluation.ndjson                optional
vectors/content.f16                   one vector per line of chunks.ndjson, same order
vectors/questions.f16                 one vector per line of questions.ndjson, same order
files/sources/<document id>/<original file name>
files/converted/<document id>.pdf     Office documents: the PDF their pages refer to
files/images/<sha256>.<ext>
```

- **Zip.** Zip64 where needed. `.ndjson` and `.json` entries are deflated. Vectors, images and source files do not compress, so they are deflated at level 0: their bytes are carried unchanged in stored blocks, and the entry can be written while it is streamed, without knowing its CRC beforehand. Readers open the package with random access, so entry order carries no meaning. Every entry carries the same fixed time, so equal content gives an identical package.
- **Order of records.** Sections, chunks and images are grouped by document; sections are numbered from 0 and chunks from ordinal 1 without gaps; questions and chunk-image links follow the order of `chunks.ndjson`, numbered from 1 per chunk.
- **NDJSON.** UTF-8, one JSON object per line, `\n` line ends, no blank lines. Field names are camelCase. Unknown fields are ignored (section 10).
- **Ids** are lowercase UUID strings. **Times** are ISO-8601 instants in UTC. **Page indexes** are 0-based.
- **Paths** inside the package use `/`, are relative, and contain no `..` segment. A reader refuses any other path.

## 4. manifest.json

```json
{
  "format": "gata-release",
  "formatVersion": "1.0.0",
  "releaseId": "0194f2c3-…",
  "name": "acme-1a2b3c4d/manuals-5e6f7a8b/r14",
  "sequence": 14,
  "channel": "QA",
  "complete": false,
  "createdAt": "2026-12-15T18:04:11Z",
  "producer": { "application": "gata-intake", "build": "0.0.1-20261215.1" },
  "customer": { "id": "…", "name": "Acme", "objectName": "acme-1a2b3c4d" },
  "project": { "id": "…", "name": "Manuals", "objectName": "manuals-5e6f7a8b" },
  "embeddingSpace": {
    "name": "qwen3-embedding-0.6b-d1024-08d53ef6c01b",
    "fingerprint": "08d53ef6c01b…",
    "spec": {
      "specVersion": 1, "modelId": "Qwen/Qwen3-Embedding-0.6B", "modelRevision": "c54f2e6e…",
      "dimension": 1024, "pooling": "LAST_TOKEN", "normalized": true, "distance": "COSINE",
      "documentTemplate": "{text}", "tokenizerSha256": "…"
    },
    "queryTemplate": "Instruct: {instruction}\nQuery:{query}",
    "canaryInstruction": "Given a question, retrieve passages that answer it",
    "vectorEncoding": "FLOAT16_LE",
    "canaries": [ { "canaryNo": 1, "role": "DOCUMENT", "text": "…", "reference": "<base64 float32 LE>" } ],
    "minCanaryCosine": 0.995
  },
  "counts": { "documents": 42, "sections": 3810, "chunks": 15233, "questions": 152330, "images": 2211, "chunkImages": 4830 },
  "excluded": [ { "documentId": "…", "title": "…", "reason": "NOT_EMBEDDED" } ],
  "evaluation": {
    "questions": 120,
    "baseline": [ { "setting": "HYBRID w0.9 q10", "mode": "HYBRID", "questionWeight": 0.9, "maxQuestions": 10, "k": 20,
                    "hitRate": { "1": 0.62, "3": 0.81, "5": 0.88, "10": 0.93 }, "mrr": 0.73, "missed": 8 } ]
  },
  "feedback": { "ratingMin": 1, "ratingMax": 5 },
  "files": [ { "path": "data/chunks.ndjson", "size": 81234567, "sha256": "…" } ]
}
```

- `files` lists every entry except `manifest.json` and `manifest.sig`, with its uncompressed size and SHA-256. A reader refuses a package with an entry missing from the list, a listed entry missing, or a size or hash that differs.
- `embeddingSpace` is the space's identity as GATA-IN stores it. `spec` holds the fields of the embedding spec; `fingerprint` is the SHA-256 of their canonical form (one `field=value` line per field in the order above, strings JSON-quoted, as `EmbeddingSpec.canonical()` writes it), and a reader refuses a manifest where the two disagree.
- GATA-CHAT builds every query as `queryTemplate` filled with the project's `queryInstruction`, and refuses the release when its embedding server fails the canaries (section 8). DOCUMENT canaries go through `documentTemplate`, QUERY canaries through `queryTemplate` with `canaryInstruction`. `reference` is the base64 of the vector's float32 values, little-endian, so the comparison starts from the exact reference.
- `evaluation` is absent when the release has no evaluation set.

## 5. Signature

`manifest.sig` signs the exact bytes of `manifest.json`. Since the manifest holds every other entry's hash, the signature covers the whole package.

```json
{ "algorithm": "Ed25519", "keyId": "3f9a0c…", "signature": "<base64>" }
```

- `algorithm` is `Ed25519` (RFC 8032) or `SHA256withECDSA` on P-256, whose signature is the DER sequence of r and s. Both are in every JDK since 15.
- `keyId` is the first 16 hex characters of the SHA-256 of the public key's DER `SubjectPublicKeyInfo`.
- A verifier takes the algorithm from the trusted key, not from the document; a document naming another algorithm than its key's is refused.
- Keys are PEM files as `openssl genpkey` and `openssl pkey -pubout` write them: an unencrypted PKCS#8 private key and an X.509 public key. `scripts/new-release-key.ps1` creates an Ed25519 pair in `deploy/keys/` and prints its key id.
- GATA-IN signs when a key pair is configured, and otherwise writes no `manifest.sig`.
- GATA-CHAT keeps a list of trusted public keys and a `require-signature` setting. An unsigned package loads only when `require-signature` is false. A signature that is present always has to verify against a trusted key, whatever the setting.
- A loader verifies the signature before it validates the package: validation proves the package matches its manifest, the signature proves who wrote the manifest.

## 6. Records

### project.json

| Field | Meaning |
|---|---|
| `id`, `name`, `objectName`, `description` | The project |
| `queryInstruction` | The project's instruction for query embedding, used with `querySpec` |
| `questionsPerChunk` | The most questions a chunk carries in this release, 0 to 20 (0 = none) |

### documents.ndjson

| Field | Meaning |
|---|---|
| `id` | Document id |
| `version`, `versionId` | Version number and id of the released version |
| `runId` | The run whose chunks are released |
| `title`, `sourceUrl`, `sourcePath` | Citation: the title, the link to the source, the folder path or page breadcrumb |
| `parentDocumentId` | The page or issue an attachment belongs to; null otherwise |
| `versionToken`, `sourceModifiedAt` | The source revision the version came from |
| `contentType`, `originalFilename`, `pageCount` | The file as received |
| `required` | `release_required` at build time |
| `sourceFile` | Package path of the original file; null when the source is a page with no file (Confluence page, Jira issue), which is cited by `sourceUrl` |
| `pageFile` | Package path of the PDF the page indexes refer to, so a citation can open it at the chunk's page: the original for a PDF, `files/converted/…` for an Office document; null for documents without pages |

A Google Doc, Sheet or Slides file is released as the `.docx`, `.xlsx` or `.pptx` it was exported to.

### sections.ndjson

The section tree of each document: `documentId`, `sectionNo`, `parentNo`, `kind`, `number`, `title`, `heading`, `sectionPath`, `depth`, `firstOrdinal`, `lastOrdinal`, `subtreeFirstOrdinal`, `subtreeLastOrdinal`, `firstPageIdx`, `lastPageIdx`. A hit expands to its section or subtree through the ordinals.

### chunks.ndjson

| Field | Meaning |
|---|---|
| `id` | Chunk id within this release |
| `documentId`, `documentVersion`, `ordinal` | The **stable key** of the chunk: the same document version always yields the same ordinals |
| `kind` | `TEXT`, `TABLE_DESCRIPTION`, `TABLE_ROWS`, `DRAWING`, `FIGURE` |
| `sectionNo`, `sectionPath` | The chunk's section |
| `header`, `text` | Shown separately; embedded together (below) |
| `tokenCount` | Tokens of the embedded text in the release's space |
| `firstPageIdx`, `lastPageIdx`, `pageLabels` | Pages, and their printed labels |
| `embedSha256` | SHA-256 of the embedded text; finds the same passage again after a re-chunk or in another version |

Lines are ordered by document, then ordinal. Line *i* has vector *i* of `vectors/content.f16`.

**Embedded text** is `header + "\n\n" + text`, or `text` alone when `header` is empty, encoded as UTF-8. `embedSha256` is its lowercase hex SHA-256; a reader checks it. A keyword index in GATA-CHAT is built from this text.

### questions.ndjson

`chunkId`, `questionNo` (1..n), `text`, `questionSha256`. Ordered by chunk (as in `chunks.ndjson`), then `questionNo`. Line *i* has vector *i* of `vectors/questions.f16`.

### Vectors

`vectors/*.f16` hold `count × dimension` IEEE-754 binary16 values, little-endian, row by row, with no header. The file size is `count × dimension × 2` bytes. Vectors are unit length when `normalized` is true, within float16 rounding; a loader that needs exact unit length normalizes them again.

### images.ndjson and chunk-images.ndjson

`images.ndjson`: `id`, `documentId`, `pageIdx`, `file` (`files/images/<sha256>.<ext>`), `sha256`, `caption`, `title`, `kind`, `description`, `width`, `height`. An image file used by several images (an icon repeated on every page) is stored once.

`chunk-images.ndjson`: `chunkId`, `imageId`, `via` (`DESCRIBES`, `CONTAINS`, `DRAWING`, `REFERENCES`), `position` (the image's place among the chunk's images, from 1: strongest link first, then document order). This is `gata_chunk_images` for the released chunks: show `DESCRIBES`, `CONTAINS` and `DRAWING` images with the passage, and `REFERENCES` images as related.

Images are scaled so that their longer edge is at most the release's `max-edge` setting; smaller ones are kept at their size.

### evaluation.ndjson

The project's evaluation set, one question per line: `id`, `question`, `group` (optional), and `expect` with `pages` (printed page labels), `sections` (substrings of the section path), `contains` (substrings of header and text) and `documents` (original file names, optional). A chunk answers when it matches any of pages, sections or contains and, when documents are given, comes from one of them; matches ignore case. These are the rules of `POST /api/v1/search/evaluate`. `manifest.evaluation.baseline` holds GATA-IN's scores for it, one entry per setting of its grid.

## 7. Feedback bundle

GATA-CHAT writes one or more bundles; GATA-IN imports them, sideloaded or sent through sync (section 9). A bundle holds feedback of one project only. File name: `feedback.<bundle id>.gata.zip`.

```
manifest.json          format "gata-feedback", formatVersion, bundleId, projectId, createdAt,
                       producer { application, build, installId }, releases [ releaseId… ], records, files
manifest.sig           optional, as in section 5
feedback.ndjson
```

`releases` names every release a record refers to, each once; `records` counts the lines of `feedback.ndjson`; `files` lists every entry with its size and SHA-256, as in a release. `installId` is GATA-CHAT's id for the install, so GATA-IN can tell sites apart without knowing their users.

One record per answered query:

| Field | Meaning |
|---|---|
| `feedbackId` | UUIDv7; GATA-IN drops a record it already has |
| `releaseId`, `spaceFingerprint`, `queryHash` | The data and the query vectors the answer used. The release identifies the project and customer |
| `askedAt`, `ratedAt` | `ratedAt` is set exactly when the user gave a rating, a comment, or a judgment of a result, and is not before `askedAt`. A query never rated is still sent: the questions people ask become evaluation questions |
| `query` | The question as typed |
| `search` | `mode`, `questionWeight`, `maxQuestions`, `k` |
| `answer`, `answerModel` | The answer that was rated and the model that wrote it |
| `rating` | Integer in the release's `feedback.ratingMin..ratingMax`, or null |
| `comment` | Free text, or null |
| `userRef` | Pseudonymous user id chosen by GATA-CHAT, or null; never a name or address |
| `results` | Every chunk shown, ranked 1.. in order: `chunkId`, `documentId`, `documentVersion`, `ordinal`, `embedSha256`, `rank`, `score`, `lists` (`CONTENT`, `QUESTION`, `KEYWORD`, in that order), `cited`, `relevant` (true, false or null) |

GATA-IN refuses a whole bundle that names a release it did not build, or a release of another project than the bundle's. It also refuses a bundle whose entries differ from its manifest, a repeated `feedbackId`, a record whose `spaceFingerprint` is not its release's, and a rating outside the release's scale. A signed bundle is verified as a release is (section 5). Runs of a release that has not been retired cannot be deleted, so every `(documentId, documentVersion, ordinal)` in a record resolves.

## 8. Loading a release

GATA-CHAT takes these steps in order and stops at the first failure:

1. Verify `manifest.sig`, or accept an unsigned package as section 5 allows.
2. Check `format` and `formatVersion` (section 10), and that `channel` is one the install accepts.
3. Check every entry against `files`, and every count against the records and vector file sizes.
4. Run the canaries against the local embedding server, built from `querySpec`; every cosine must be at least `minCanaryCosine`.
5. Build a new store from the package. The loaded release stays in service meanwhile.
6. Run `evaluation.ndjson` through the new store and compare with `evaluation.baseline`. A drop greater than the configured margin is logged as a warning and does not stop the load.
7. Switch to the new store in one step. The previous release stays available for rollback.

Every load starts from a local package file. A sideloaded file and an online sync differ only in how the file arrives.

## 9. Online sync

GATA-IN serves the published releases of a project, and accepts its feedback, under `/api/v1/sync/projects/{projectId}`. These endpoints take only that project's sync key; the administrative API key does not open them, and a sync key opens nothing else.

### Sync keys

- A key is 32 random bytes, written as `gsk_` followed by their base64url form. The prefix makes a leaked key easy to find in logs and repositories.
- GATA-IN stores only the key's SHA-256 and its first 8 characters (to tell keys apart in lists). A key is shown once, when it is created.
- A project has at most two active keys, so a key can be replaced without a gap: create the new one, move the installs, revoke the old one.
- The client sends `Authorization: Bearer <key>`. A missing, unknown or revoked key gets 401. A key of another project gets 404, so a key does not reveal which other projects exist.
- Outside development the sync endpoints are served over TLS only, because the key is a bearer secret.

The key proves to GATA-IN who is asking; the manifest signature (section 5) proves to GATA-CHAT what it received. Sync uses both.

### Endpoints

| Endpoint | Does |
|---|---|
| `GET …/releases?channel=PRODUCTION&after=13` | `PUBLISHED` releases of the project, by sequence, optionally of given channels and after a sequence: `releaseId`, `name`, `sequence`, `channel`, `complete`, `createdAt`, `formatVersion`, `spaceFingerprint`, `size`, `sha256`, `keyId` |
| `GET …/releases/{releaseId}/manifest` | `manifest.json`, and `manifest.sig` in the `X-Gata-Signature` header when signed, so a client can check channel, space and signature before downloading the package |
| `GET …/releases/{releaseId}/package` | The package. `ETag` is the package's SHA-256; `Range` requests are honored, so an interrupted download resumes |
| `POST …/feedback` | One feedback bundle as the request body (`application/zip`). Refused when it names a release of another project. Returns how many records were new and how many were already imported; sending a bundle again changes nothing |

Retired releases are not listed and cannot be downloaded. Errors are ProblemDetail documents.

### Client

GATA-CHAT polls the release list at a configured interval, downloads a release it accepts into a temporary file, checks the file's SHA-256 against the list, and hands the file to the loading steps of section 8. It sends its feedback bundles on the same schedule and deletes each one once GATA-IN has confirmed it.

## 10. Versions

`formatVersion` is semantic. A reader refuses a major version it does not know. Within a major version, new fields and new optional entries may appear, and a reader ignores what it does not know. A field is never removed or redefined within a major version.
