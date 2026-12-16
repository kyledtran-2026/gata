-- The tables of one loaded release, for release format 1. Not a Flyway migration: the store runs
-- this for every release it loads, with ${schema} and ${dimension} filled in, then fills the tables,
-- then runs indexes.sql. A change here needs a new ReleaseLayout.VERSION.
--
-- No foreign keys or checks: the release is validated before it is loaded, and never changes after.

CREATE SCHEMA ${schema};

COMMENT ON SCHEMA ${schema} IS 'One loaded release; catalog.releases names it. Never changed after loading, dropped as a whole.';

CREATE TABLE ${schema}.documents (
    id                 UUID NOT NULL,
    version            INTEGER NOT NULL,
    version_id         UUID NOT NULL,
    run_id             UUID NOT NULL,
    title              TEXT NOT NULL,
    source_url         TEXT,
    source_path        TEXT,
    parent_document_id UUID,
    version_token      TEXT,
    source_modified_at TIMESTAMPTZ,
    content_type       TEXT,
    original_filename  TEXT NOT NULL,
    page_count         INTEGER,
    required           BOOLEAN NOT NULL,
    source_file        TEXT,
    page_file          TEXT
);

COMMENT ON TABLE ${schema}.documents IS 'Released document versions and how to cite them (data/documents.ndjson).';
COMMENT ON COLUMN ${schema}.documents.id IS 'Document id.';
COMMENT ON COLUMN ${schema}.documents.version IS 'Version number; part of a chunk''s stable key.';
COMMENT ON COLUMN ${schema}.documents.version_id IS 'Id of the released version.';
COMMENT ON COLUMN ${schema}.documents.run_id IS 'GATA-Intake run whose chunks are released.';
COMMENT ON COLUMN ${schema}.documents.title IS 'Title shown in citations.';
COMMENT ON COLUMN ${schema}.documents.source_url IS 'Link to the item in its source; NULL for uploads.';
COMMENT ON COLUMN ${schema}.documents.source_path IS 'Folder path or page breadcrumb in the source.';
COMMENT ON COLUMN ${schema}.documents.parent_document_id IS 'Page or issue an attachment belongs to.';
COMMENT ON COLUMN ${schema}.documents.version_token IS 'The source''s revision marker.';
COMMENT ON COLUMN ${schema}.documents.source_modified_at IS 'When the source last changed the item.';
COMMENT ON COLUMN ${schema}.documents.content_type IS 'Media type of the file as received.';
COMMENT ON COLUMN ${schema}.documents.original_filename IS 'File name as received.';
COMMENT ON COLUMN ${schema}.documents.page_count IS 'Pages; NULL for documents without pages.';
COMMENT ON COLUMN ${schema}.documents.required IS 'Whether the project could not be released without it.';
COMMENT ON COLUMN ${schema}.documents.source_file IS 'Package path of the original file; NULL for a page cited by source_url.';
COMMENT ON COLUMN ${schema}.documents.page_file IS 'Package path of the PDF the page indexes refer to; NULL without pages.';

CREATE TABLE ${schema}.sections (
    document_id           UUID NOT NULL,
    section_no            INTEGER NOT NULL,
    parent_no             INTEGER,
    kind                  TEXT NOT NULL,
    number                TEXT,
    title                 TEXT NOT NULL,
    heading               TEXT NOT NULL,
    section_path          TEXT NOT NULL,
    depth                 INTEGER NOT NULL,
    first_ordinal         INTEGER,
    last_ordinal          INTEGER,
    subtree_first_ordinal INTEGER,
    subtree_last_ordinal  INTEGER,
    first_page_idx        INTEGER,
    last_page_idx         INTEGER
);

COMMENT ON TABLE ${schema}.sections IS 'Section tree of each document (data/sections.ndjson); a hit expands through its ordinals.';
COMMENT ON COLUMN ${schema}.sections.document_id IS 'The document.';
COMMENT ON COLUMN ${schema}.sections.section_no IS 'Number within the document, from 0 for the root.';
COMMENT ON COLUMN ${schema}.sections.parent_no IS 'section_no of the parent; NULL for the root.';
COMMENT ON COLUMN ${schema}.sections.kind IS 'What opened the section (ROOT, CHAPTER, NUMBERED, ...).';
COMMENT ON COLUMN ${schema}.sections.number IS 'Printed section number.';
COMMENT ON COLUMN ${schema}.sections.title IS 'Title without the number; empty for the root.';
COMMENT ON COLUMN ${schema}.sections.heading IS 'Heading as a reader quotes it; empty for the root.';
COMMENT ON COLUMN ${schema}.sections.section_path IS 'Headings from the top of the document down to this section.';
COMMENT ON COLUMN ${schema}.sections.depth IS '0 for the root.';
COMMENT ON COLUMN ${schema}.sections.first_ordinal IS 'First chunk directly in the section; NULL when it has none.';
COMMENT ON COLUMN ${schema}.sections.last_ordinal IS 'Last chunk directly in the section.';
COMMENT ON COLUMN ${schema}.sections.subtree_first_ordinal IS 'First chunk of the section or its descendants.';
COMMENT ON COLUMN ${schema}.sections.subtree_last_ordinal IS 'Last chunk of the section or its descendants.';
COMMENT ON COLUMN ${schema}.sections.first_page_idx IS 'First page, 0-based.';
COMMENT ON COLUMN ${schema}.sections.last_page_idx IS 'Last page, 0-based.';

-- tsv is built from the embedded text and the trigram index from text, as GATA-Intake does: its
-- evaluation scores only hold for the same keyword search.
CREATE TABLE ${schema}.chunks (
    id               UUID NOT NULL,
    document_id      UUID NOT NULL,
    document_version INTEGER NOT NULL,
    ordinal          INTEGER NOT NULL,
    kind             TEXT NOT NULL,
    section_no       INTEGER NOT NULL,
    section_path     TEXT NOT NULL,
    header           TEXT NOT NULL,
    text             TEXT NOT NULL,
    token_count      INTEGER NOT NULL,
    first_page_idx   INTEGER NOT NULL,
    last_page_idx    INTEGER NOT NULL,
    page_labels      TEXT[] NOT NULL,
    embed_sha256     TEXT NOT NULL,
    tsv              TSVECTOR NOT NULL GENERATED ALWAYS AS (
        to_tsvector('english', CASE WHEN header = '' THEN text ELSE header || E'\n\n' || text END)) STORED
);

COMMENT ON TABLE ${schema}.chunks IS 'Passages that are searched and cited (data/chunks.ndjson). Their vectors are in chunk_vectors.';
COMMENT ON COLUMN ${schema}.chunks.id IS 'Chunk id within this release.';
COMMENT ON COLUMN ${schema}.chunks.document_id IS 'The document; with document_version and ordinal, the chunk''s stable key.';
COMMENT ON COLUMN ${schema}.chunks.document_version IS 'Version number of the document.';
COMMENT ON COLUMN ${schema}.chunks.ordinal IS 'Place in the document''s reading order, from 1 without gaps.';
COMMENT ON COLUMN ${schema}.chunks.kind IS 'TEXT, TABLE_DESCRIPTION, TABLE_ROWS, DRAWING or FIGURE.';
COMMENT ON COLUMN ${schema}.chunks.section_no IS 'The chunk''s section.';
COMMENT ON COLUMN ${schema}.chunks.section_path IS 'Headings down to the chunk''s section.';
COMMENT ON COLUMN ${schema}.chunks.header IS 'Document line and breadcrumb, shown apart from the text.';
COMMENT ON COLUMN ${schema}.chunks.text IS 'The content.';
COMMENT ON COLUMN ${schema}.chunks.token_count IS 'Tokens of header and text in the release''s embedding space.';
COMMENT ON COLUMN ${schema}.chunks.first_page_idx IS 'First page, 0-based.';
COMMENT ON COLUMN ${schema}.chunks.last_page_idx IS 'Last page, 0-based.';
COMMENT ON COLUMN ${schema}.chunks.page_labels IS 'Printed labels of the pages, for citations.';
COMMENT ON COLUMN ${schema}.chunks.embed_sha256 IS 'SHA-256 of the embedded text; finds the same passage in another release.';
COMMENT ON COLUMN ${schema}.chunks.tsv IS 'English full-text form of the embedded text (header, blank line, text).';

-- Vectors have tables of their own, so reading a chunk's text never reads past its vector.
-- halfvec is the float16 the package holds, so nothing is lost. PLAIN keeps a vector in its row:
-- one of 1024 dimensions is just over the size Postgres would otherwise move to a side table, which
-- costs an extra lookup per vector.
CREATE TABLE ${schema}.chunk_vectors (
    chunk_id  UUID NOT NULL,
    embedding HALFVEC(${dimension}) NOT NULL
);
ALTER TABLE ${schema}.chunk_vectors ALTER COLUMN embedding SET STORAGE PLAIN;

COMMENT ON TABLE ${schema}.chunk_vectors IS 'Content vector of every chunk (vectors/content.f16).';
COMMENT ON COLUMN ${schema}.chunk_vectors.chunk_id IS 'The chunk.';
COMMENT ON COLUMN ${schema}.chunk_vectors.embedding IS 'Vector of the chunk''s embedded text in the release''s space.';

CREATE TABLE ${schema}.questions (
    chunk_id        UUID NOT NULL,
    question_no     INTEGER NOT NULL,
    text            TEXT NOT NULL,
    question_sha256 TEXT NOT NULL
);

COMMENT ON TABLE ${schema}.questions IS 'Questions each chunk answers (data/questions.ndjson).';
COMMENT ON COLUMN ${schema}.questions.chunk_id IS 'The chunk that answers the question.';
COMMENT ON COLUMN ${schema}.questions.question_no IS 'From 1, the most likely question.';
COMMENT ON COLUMN ${schema}.questions.text IS 'The question.';
COMMENT ON COLUMN ${schema}.questions.question_sha256 IS 'SHA-256 of text.';

CREATE TABLE ${schema}.question_vectors (
    chunk_id    UUID NOT NULL,
    question_no INTEGER NOT NULL,
    embedding   HALFVEC(${dimension}) NOT NULL
);
ALTER TABLE ${schema}.question_vectors ALTER COLUMN embedding SET STORAGE PLAIN;

COMMENT ON TABLE ${schema}.question_vectors IS 'Vector of every question (vectors/questions.f16).';
COMMENT ON COLUMN ${schema}.question_vectors.chunk_id IS 'The chunk that answers the question.';
COMMENT ON COLUMN ${schema}.question_vectors.question_no IS 'The question''s number; a search can be limited to the first few.';
COMMENT ON COLUMN ${schema}.question_vectors.embedding IS 'Vector of the question in the release''s space.';

CREATE TABLE ${schema}.images (
    id          UUID NOT NULL,
    document_id UUID NOT NULL,
    page_idx    INTEGER NOT NULL,
    file        TEXT NOT NULL,
    sha256      TEXT NOT NULL,
    caption     TEXT,
    title       TEXT,
    kind        TEXT,
    description TEXT,
    width       INTEGER NOT NULL,
    height      INTEGER NOT NULL
);

COMMENT ON TABLE ${schema}.images IS 'Images linked to chunks (data/images.ndjson). The files are in the object store.';
COMMENT ON COLUMN ${schema}.images.id IS 'Image id.';
COMMENT ON COLUMN ${schema}.images.document_id IS 'The document the image is from.';
COMMENT ON COLUMN ${schema}.images.page_idx IS 'Page, 0-based.';
COMMENT ON COLUMN ${schema}.images.file IS 'Package path; several images can share one file.';
COMMENT ON COLUMN ${schema}.images.sha256 IS 'SHA-256 of the file.';
COMMENT ON COLUMN ${schema}.images.caption IS 'Printed caption.';
COMMENT ON COLUMN ${schema}.images.title IS 'Short title from the vision model.';
COMMENT ON COLUMN ${schema}.images.kind IS 'What the vision model judged it to be, such as DIAGRAM.';
COMMENT ON COLUMN ${schema}.images.description IS 'Description from the vision model.';
COMMENT ON COLUMN ${schema}.images.width IS 'Width of the file in pixels.';
COMMENT ON COLUMN ${schema}.images.height IS 'Height of the file in pixels.';

CREATE TABLE ${schema}.chunk_images (
    chunk_id UUID NOT NULL,
    image_id UUID NOT NULL,
    via      TEXT NOT NULL,
    position INTEGER NOT NULL
);

COMMENT ON TABLE ${schema}.chunk_images IS 'Which images come with a chunk (data/chunk-images.ndjson).';
COMMENT ON COLUMN ${schema}.chunk_images.chunk_id IS 'The chunk.';
COMMENT ON COLUMN ${schema}.chunk_images.image_id IS 'The image.';
COMMENT ON COLUMN ${schema}.chunk_images.via IS 'DESCRIBES, CONTAINS or DRAWING: shown with the passage. REFERENCES: shown as related.';
COMMENT ON COLUMN ${schema}.chunk_images.position IS 'Place among the chunk''s images, from 1, strongest link first.';
