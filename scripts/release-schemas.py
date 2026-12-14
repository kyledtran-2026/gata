"""Writes the GATA package JSON Schemas (draft 2020-12), one self-contained file per document type.

The schema files in gata-core/src/main/resources/net/peaxy/gata/core/release/schema/ are the
normative format for readers in other languages; this script is how they are produced, so shared
types (UUID, SHA-256, package path) are identical in all of them. After changing the format:

    python scripts/release-schemas.py gata-core/src/main/resources/net/peaxy/gata/core/release/schema

then run SchemaConformanceTest, which checks that core's records and the schemas agree.
Each file is self-contained (no $ref between files), so any draft 2020-12 validator can load one
schema and check one document without a schema registry.
"""
import json, sys, os

OUT = sys.argv[1]
BASE = "https://schemas.peaxy.net/gata/package/1/"

def null(s):  # optional field: absent, or explicitly null
    return {"anyOf": [s, {"type": "null"}]}

UUID = {"type": "string", "pattern": "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", "description": "Lowercase UUID."}
SHA256 = {"type": "string", "pattern": "^[0-9a-f]{64}$", "description": "Lowercase hex SHA-256."}
INSTANT = {"type": "string", "format": "date-time", "pattern": "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z$", "description": "ISO-8601 instant in UTC."}
TEXT = {"type": "string", "pattern": "\\S", "description": "Not blank."}
STR = {"type": "string"}
OBJECT_NAME = {"type": "string", "pattern": "^[a-z0-9][a-z0-9._-]*$"}
VERSION = {"type": "string", "pattern": "^(0|[1-9]\\d{0,8})\\.(0|[1-9]\\d{0,8})\\.(0|[1-9]\\d{0,8})$"}
PATH = {"type": "string", "maxLength": 512,
        "pattern": "^(?!/)(?!.*//)(?!(.*/)?\\.{1,2}(/|$))[^\\\\:\\u0000-\\u001f\\u007f]+(?<!/)$",
        "description": "Relative package path: '/' separated, no empty, '.' or '..' segments, no backslash, colon, or control character."}
BASE64 = {"type": "string", "pattern": "^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$", "minLength": 4}
def i(minimum=None, maximum=None):
    s = {"type": "integer"}
    if minimum is not None: s["minimum"] = minimum
    if maximum is not None: s["maximum"] = maximum
    return s
def share(): return {"type": "number", "minimum": 0, "maximum": 1}
def enum(*v): return {"type": "string", "enum": list(v)}
def arr(items, **kw): return {"type": "array", "items": items, **kw}

def obj(props, required, **extra):
    # additionalProperties stays open: within a major version producers may add fields (format section 10).
    return {"type": "object", "properties": props, "required": required, **extra}

FILE_ENTRY = obj({"path": PATH, "size": i(0), "sha256": SHA256}, ["path", "size", "sha256"])
FILES = arr(FILE_ENTRY, description="Every entry except manifest.json and manifest.sig, with its uncompressed size and SHA-256.")
OWNER = obj({"id": UUID, "name": TEXT, "objectName": OBJECT_NAME}, ["id", "name", "objectName"])
SEARCH_MODE = enum("VECTOR", "KEYWORD", "HYBRID")

SPEC = obj({
    "specVersion": i(1), "modelId": TEXT, "modelRevision": TEXT, "dimension": i(1, 16000),
    "pooling": enum("LAST_TOKEN", "MEAN", "CLS"), "normalized": {"type": "boolean"}, "distance": enum("COSINE"),
    "documentTemplate": {"type": "string", "pattern": "\\{text\\}"}, "tokenizerSha256": SHA256},
    ["specVersion", "modelId", "modelRevision", "dimension", "pooling", "normalized", "distance", "documentTemplate", "tokenizerSha256"])
SPACE = obj({
    "name": TEXT, "fingerprint": {**SHA256, "description": "SHA-256 of the spec's canonical form (EmbeddingSpec.canonical())."},
    "spec": SPEC, "queryTemplate": {"type": "string", "pattern": "\\{query\\}"}, "canaryInstruction": STR,
    "vectorEncoding": enum("FLOAT16_LE"),
    "canaries": arr(obj({"canaryNo": i(1), "role": enum("DOCUMENT", "QUERY"), "text": TEXT,
                         "reference": {**BASE64, "description": "Base64 of the reference vector's float32 values, little-endian."}},
                        ["canaryNo", "role", "text", "reference"]), minItems=1),
    "minCanaryCosine": {"type": "number", "exclusiveMinimum": 0, "maximum": 1}},
    ["name", "fingerprint", "spec", "queryTemplate", "canaryInstruction", "vectorEncoding", "canaries", "minCanaryCosine"])
BASELINE = obj({"setting": TEXT, "mode": SEARCH_MODE, "questionWeight": {"type": "number", "minimum": 0},
                "maxQuestions": i(0), "k": i(1),
                "hitRate": {"type": "object", "propertyNames": {"pattern": "^[1-9][0-9]*$"}, "additionalProperties": share()},
                "mrr": share(), "missed": i(0)},
               ["setting", "mode", "questionWeight", "maxQuestions", "k", "hitRate", "mrr", "missed"])

MANIFEST = obj({
    "format": {"const": "gata-release"}, "formatVersion": VERSION, "releaseId": UUID,
    "name": {"type": "string", "pattern": "^[a-z0-9][a-z0-9._-]*/[a-z0-9][a-z0-9._-]*/r[1-9][0-9]{0,8}$"},
    "sequence": i(1), "channel": enum("QA", "VALIDATION", "PRODUCTION"), "complete": {"type": "boolean"},
    "createdAt": INSTANT, "producer": obj({"application": TEXT, "build": TEXT}, ["application", "build"]),
    "customer": OWNER, "project": OWNER, "embeddingSpace": SPACE,
    "counts": obj({k: i(0) for k in ["documents", "sections", "chunks", "questions", "images", "chunkImages"]},
                  ["documents", "sections", "chunks", "questions", "images", "chunkImages"]),
    "excluded": arr(obj({"documentId": UUID, "title": TEXT, "reason": enum("NO_ACTIVE_RUN", "NOT_EMBEDDED", "QUESTIONS_MISSING")},
                        ["documentId", "title", "reason"])),
    "evaluation": null(obj({"questions": i(1), "baseline": arr(BASELINE, minItems=1)}, ["questions", "baseline"])),
    "feedback": obj({"ratingMin": i(), "ratingMax": i()}, ["ratingMin", "ratingMax"]),
    "files": FILES},
    ["format", "formatVersion", "releaseId", "name", "sequence", "channel", "complete", "createdAt", "producer",
     "customer", "project", "embeddingSpace", "counts", "feedback", "files"],
    # complete is true exactly when nothing is excluded, and PRODUCTION is always complete.
    allOf=[
        {"if": {"properties": {"complete": {"const": True}}}, "then": {"properties": {"excluded": {"maxItems": 0}}}},
        {"if": {"properties": {"complete": {"const": False}}}, "then": {"required": ["excluded"], "properties": {"excluded": {"minItems": 1}}}},
        {"if": {"properties": {"channel": {"const": "PRODUCTION"}}}, "then": {"properties": {"complete": {"const": True}}}}])

SIGNATURE = obj({"algorithm": enum("Ed25519", "SHA256withECDSA"), "keyId": {"type": "string", "pattern": "^[0-9a-f]{16}$"},
                 "signature": BASE64}, ["algorithm", "keyId", "signature"])

PROJECT = obj({"id": UUID, "name": TEXT, "objectName": OBJECT_NAME, "description": null(STR),
               "queryInstruction": TEXT, "questionsPerChunk": i(0, 20)},
              ["id", "name", "objectName", "queryInstruction", "questionsPerChunk"])

DOCUMENT = obj({"id": UUID, "version": i(1), "versionId": UUID, "runId": UUID, "title": TEXT,
                "sourceUrl": null(STR), "sourcePath": null(STR), "parentDocumentId": null(UUID),
                "versionToken": null(STR), "sourceModifiedAt": null(INSTANT), "contentType": null(STR),
                "originalFilename": TEXT, "pageCount": null(i(0)), "required": {"type": "boolean"},
                "sourceFile": null(PATH), "pageFile": null(PATH)},
               ["id", "version", "versionId", "runId", "title", "originalFilename", "required"])

NUM = null(i(0))
SECTION = obj({"documentId": UUID, "sectionNo": i(0), "parentNo": NUM, "kind": TEXT, "number": null(STR),
               "title": STR, "heading": STR, "sectionPath": STR, "depth": i(0),
               "firstOrdinal": null(i(1)), "lastOrdinal": null(i(1)), "subtreeFirstOrdinal": null(i(1)),
               "subtreeLastOrdinal": null(i(1)), "firstPageIdx": NUM, "lastPageIdx": NUM},
              ["documentId", "sectionNo", "kind", "title", "heading", "sectionPath", "depth"])

CHUNK = obj({"id": UUID, "documentId": UUID, "documentVersion": i(1), "ordinal": i(1),
             "kind": enum("TEXT", "TABLE_DESCRIPTION", "TABLE_ROWS", "DRAWING", "FIGURE"), "sectionNo": i(0),
             "sectionPath": STR, "header": STR, "text": TEXT, "tokenCount": i(1), "firstPageIdx": i(0),
             "lastPageIdx": i(0), "pageLabels": arr(STR),
             "embedSha256": {**SHA256, "description": "SHA-256 of header + \"\\n\\n\" + text (text alone when header is empty), UTF-8."}},
            ["id", "documentId", "documentVersion", "ordinal", "kind", "sectionNo", "sectionPath", "header", "text",
             "tokenCount", "firstPageIdx", "lastPageIdx", "embedSha256"])

QUESTION = obj({"chunkId": UUID, "questionNo": i(1, 20), "text": TEXT, "questionSha256": SHA256},
               ["chunkId", "questionNo", "text", "questionSha256"])

IMAGE = obj({"id": UUID, "documentId": UUID, "pageIdx": i(0),
             "file": {**PATH, "pattern": "^files/images/[0-9a-f]{64}\\.[a-z0-9]{1,12}$"}, "sha256": SHA256,
             "caption": null(STR), "title": null(STR), "kind": null(STR), "description": null(STR),
             "width": i(1), "height": i(1)},
            ["id", "documentId", "pageIdx", "file", "sha256", "width", "height"])

CHUNK_IMAGE = obj({"chunkId": UUID, "imageId": UUID, "via": enum("DESCRIBES", "CONTAINS", "DRAWING", "REFERENCES"),
                   "position": i(1)}, ["chunkId", "imageId", "via", "position"])

EXPECT = obj({k: arr(STR) for k in ["pages", "sections", "contains", "documents"]}, [],
             anyOf=[{"required": [k], "properties": {k: {"minItems": 1}}} for k in ["pages", "sections", "contains"]])
EVALUATION = obj({"id": TEXT, "question": TEXT, "group": null(STR), "expect": EXPECT}, ["id", "question", "expect"])

FEEDBACK_MANIFEST = obj({
    "format": {"const": "gata-feedback"}, "formatVersion": VERSION, "bundleId": UUID, "projectId": UUID,
    "createdAt": INSTANT, "producer": obj({"application": TEXT, "build": TEXT, "installId": TEXT}, ["application", "build", "installId"]),
    "releases": arr(UUID, minItems=1, uniqueItems=True), "records": i(0), "files": FILES},
    ["format", "formatVersion", "bundleId", "projectId", "createdAt", "producer", "releases", "records", "files"])

RESULT = obj({"chunkId": UUID, "documentId": UUID, "documentVersion": i(1), "ordinal": i(1), "embedSha256": SHA256,
              "rank": i(1), "score": {"type": "number"},
              "lists": arr(enum("CONTENT", "QUESTION", "KEYWORD"), minItems=1, uniqueItems=True),
              "cited": {"type": "boolean"}, "relevant": null({"type": "boolean"})},
             ["chunkId", "documentId", "documentVersion", "ordinal", "embedSha256", "rank", "score", "lists", "cited"])
FEEDBACK = obj({
    "feedbackId": UUID, "releaseId": UUID, "spaceFingerprint": SHA256, "queryHash": SHA256, "askedAt": INSTANT,
    "ratedAt": null(INSTANT), "query": TEXT,
    "search": obj({"mode": SEARCH_MODE, "questionWeight": {"type": "number", "minimum": 0}, "maxQuestions": i(0), "k": i(1)},
                  ["mode", "questionWeight", "maxQuestions", "k"]),
    "answer": null(STR), "answerModel": null(STR),
    "rating": null({**i(), "description": "Within the release's feedback.ratingMin..ratingMax; checked against the release."}),
    "comment": null(STR),
    "userRef": null({"type": "string", "maxLength": 200, "allOf": [{"pattern": "^[^@]*$"}, {"pattern": "\\S"}],
                     "description": "Pseudonymous; never a name or an address, so never an @."}),
    "results": arr(RESULT)},
    ["feedbackId", "releaseId", "spaceFingerprint", "queryHash", "askedAt", "query", "search"],
    # ratedAt goes with a rating or comment (a judged result also sets it; that is checked by the reader).
    allOf=[{"if": {"anyOf": [{"required": ["rating"], "properties": {"rating": {"type": "integer"}}},
                             {"required": ["comment"], "properties": {"comment": {"type": "string"}}}]},
            "then": {"required": ["ratedAt"], "properties": {"ratedAt": INSTANT}}}])

SCHEMAS = {
    "manifest": ("manifest.json of a release", MANIFEST),
    "signature": ("manifest.sig of a release or feedback bundle", SIGNATURE),
    "project": ("data/project.json", PROJECT),
    "document": ("A line of data/documents.ndjson", DOCUMENT),
    "section": ("A line of data/sections.ndjson", SECTION),
    "chunk": ("A line of data/chunks.ndjson; line i has vector i of vectors/content.f16", CHUNK),
    "question": ("A line of data/questions.ndjson; line i has vector i of vectors/questions.f16", QUESTION),
    "image": ("A line of data/images.ndjson", IMAGE),
    "chunk-image": ("A line of data/chunk-images.ndjson", CHUNK_IMAGE),
    "evaluation": ("A line of data/evaluation.ndjson", EVALUATION),
    "feedback-manifest": ("manifest.json of a feedback bundle", FEEDBACK_MANIFEST),
    "feedback": ("A line of feedback.ndjson", FEEDBACK),
}

os.makedirs(OUT, exist_ok=True)
for name, (title, schema) in SCHEMAS.items():
    doc = {"$schema": "https://json-schema.org/draft/2020-12/schema", "$id": BASE + name + ".schema.json",
           "title": title,
           "description": "GATA package format 1.x (claude/release-format.md). Checks one document on its own; "
                          "references between records, counts, and hashes are checked by the package validator.",
           **schema}
    with open(os.path.join(OUT, name + ".schema.json"), "w", newline="\n") as f:
        json.dump(doc, f, indent=2, ensure_ascii=False)
        f.write("\n")
print("wrote", len(SCHEMAS), "schemas")
