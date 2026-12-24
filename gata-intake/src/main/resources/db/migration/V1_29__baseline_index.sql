-- Baseline indexes (claude/baseline-search-plan.md): a run's document chunked without GATA's
-- enrichment, with vectors of its own, so an evaluation can measure what the enrichment adds. Apart
-- from gata_chunks, so no search, release or export meets these rows by accident.
-- Idempotent: runs again without error.

-- ------------------------------------------------------------------ chunks

CREATE TABLE IF NOT EXISTS gata_baseline_chunks (
    id               UUID PRIMARY KEY DEFAULT uuidv7(),
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    level            VARCHAR(10) NOT NULL,
    project_id       UUID NOT NULL,
    document_id      UUID NOT NULL,
    ordinal          INTEGER NOT NULL,
    section_path     TEXT NOT NULL DEFAULT '',
    header           TEXT NOT NULL,
    text             TEXT NOT NULL,
    token_count      INTEGER NOT NULL,
    first_page_idx   INTEGER NOT NULL,
    last_page_idx    INTEGER NOT NULL,
    page_labels      TEXT[] NOT NULL DEFAULT '{}',
    element_indexes  INTEGER[] NOT NULL DEFAULT '{}',
    embed_sha256     CHAR(64) NOT NULL,
    tsv              TSVECTOR GENERATED ALWAYS AS (to_tsvector('english', gata_chunk_embed_text(header, text))) STORED,
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_baseline_chunks_ordinal_uk UNIQUE (ingestion_run_id, level, ordinal),
    CONSTRAINT gata_baseline_chunks_level_ck CHECK (level IN ('SIMPLE', 'STRUCTURE')),
    CONSTRAINT gata_baseline_chunks_ordinal_ck CHECK (ordinal > 0),
    CONSTRAINT gata_baseline_chunks_text_ck CHECK (btrim(text) <> ''),
    CONSTRAINT gata_baseline_chunks_tokens_ck CHECK (token_count > 0),
    CONSTRAINT gata_baseline_chunks_pages_ck CHECK (first_page_idx >= 0 AND last_page_idx >= first_page_idx),
    CONSTRAINT gata_baseline_chunks_embed_sha_ck
        CHECK (embed_sha256 = encode(sha256(convert_to(gata_chunk_embed_text(header, text), 'UTF8')), 'hex'))
);

CREATE INDEX IF NOT EXISTS gata_baseline_chunks_project_ix
    ON gata_baseline_chunks (project_id, level);

-- Vectors of the same embedded text are copied between levels and runs of a document.
CREATE INDEX IF NOT EXISTS gata_baseline_chunks_reuse_ix
    ON gata_baseline_chunks (document_id, embed_sha256);

CREATE INDEX IF NOT EXISTS gata_baseline_chunks_tsv_ix
    ON gata_baseline_chunks USING gin (tsv);

-- Part numbers and codes, as on gata_chunks.
CREATE INDEX IF NOT EXISTS gata_baseline_chunks_trgm_ix
    ON gata_baseline_chunks USING gin (text gin_trgm_ops);

CREATE OR REPLACE FUNCTION gata_baseline_chunks_fill() RETURNS trigger
LANGUAGE plpgsql AS $fn$
BEGIN
    SELECT d.project_id, d.id
    INTO NEW.project_id, NEW.document_id
    FROM gata_ingestion_runs r
    JOIN gata_document_versions v ON v.id = r.version_id
    JOIN gata_documents d ON d.id = v.document_id
    WHERE r.id = NEW.ingestion_run_id;
    RETURN NEW;
END;
$fn$;

COMMENT ON FUNCTION gata_baseline_chunks_fill() IS
    'Trigger function that sets a baseline chunk''s project_id and document_id from its run, so they cannot disagree with the run whatever the inserting code passes.';

CREATE OR REPLACE TRIGGER gata_baseline_chunks_fill
    BEFORE INSERT ON gata_baseline_chunks
    FOR EACH ROW EXECUTE FUNCTION gata_baseline_chunks_fill();

COMMENT ON TABLE gata_baseline_chunks IS
    'Chunks of a run''s document without GATA''s enrichment, one set per level, built on request to compare retrieval with and without it. For evaluation only: never released, exported or searched unless a request names the level. A build replaces the run''s rows of its level.';
COMMENT ON COLUMN gata_baseline_chunks.id IS
    'Baseline chunk id (UUIDv7). Not a gata_chunks id.';
COMMENT ON COLUMN gata_baseline_chunks.ingestion_run_id IS
    'Run whose stored parser output the chunk was built from. Searches read the active run of each document only.';
COMMENT ON COLUMN gata_baseline_chunks.level IS
    'SIMPLE: the parser''s text in fixed-size chunks with overlap, under the file name (SimpleChunker). STRUCTURE: step 400''s chunker without stored tables, image descriptions or the chat model''s text decisions (StructureBaseline).';
COMMENT ON COLUMN gata_baseline_chunks.project_id IS
    'Project of the run''s document, set by trigger, so searches filter by project without joins.';
COMMENT ON COLUMN gata_baseline_chunks.document_id IS
    'Document of the run, set by trigger.';
COMMENT ON COLUMN gata_baseline_chunks.ordinal IS
    'Position in the document within the level, from 1.';
COMMENT ON COLUMN gata_baseline_chunks.section_path IS
    'Section breadcrumb, as gata_chunks.section_path; empty for SIMPLE, which has no sections, and for content before the first heading.';
COMMENT ON COLUMN gata_baseline_chunks.header IS
    'Embedded in front of the text: the file name for SIMPLE (empty when it would take more than half of a chunk), the document line and breadcrumb for STRUCTURE.';
COMMENT ON COLUMN gata_baseline_chunks.text IS
    'The chunk''s content.';
COMMENT ON COLUMN gata_baseline_chunks.token_count IS
    'Tokens of gata_chunk_embed_text(header, text) by the embedding model''s tokenizer, without special tokens.';
COMMENT ON COLUMN gata_baseline_chunks.first_page_idx IS
    'First page of the chunk, 0-based, overlap included.';
COMMENT ON COLUMN gata_baseline_chunks.last_page_idx IS
    'Last page of the chunk, 0-based.';
COMMENT ON COLUMN gata_baseline_chunks.page_labels IS
    'Printed labels of the chunk''s pages, as gata_chunks.page_labels. Only for grading an evaluation''s expected pages: never embedded or searched.';
COMMENT ON COLUMN gata_baseline_chunks.element_indexes IS
    'MinerU content-list elements the chunk came from, ascending.';
COMMENT ON COLUMN gata_baseline_chunks.embed_sha256 IS
    'SHA-256 of gata_chunk_embed_text(header, text), checked by a constraint. A build copies a stored vector of the same document with the same hash instead of calling the model.';
COMMENT ON COLUMN gata_baseline_chunks.tsv IS
    'Full-text vector of header and text, as gata_chunks.tsv, so keyword search treats every level alike.';
COMMENT ON COLUMN gata_baseline_chunks.created IS
    'When the build wrote the row.';

-- ------------------------------------------------------------------ vectors

-- No HNSW index: an evaluation scans one project's rows of one level exactly, which is fast at this
-- size and keeps approximate recall out of the comparison.
CREATE TABLE IF NOT EXISTS gata_baseline_embeddings (
    space_id  SMALLINT NOT NULL
              REFERENCES gata_embedding_spaces (id) ON DELETE CASCADE,
    chunk_id  UUID NOT NULL
              REFERENCES gata_baseline_chunks (id) ON DELETE CASCADE,
    embedding vector NOT NULL,
    created   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_baseline_embeddings_pk PRIMARY KEY (space_id, chunk_id)
);

-- Deleting chunks cascades here; without this index every cascade scans the table.
CREATE INDEX IF NOT EXISTS gata_baseline_embeddings_chunk_ix
    ON gata_baseline_embeddings (chunk_id);

CREATE OR REPLACE TRIGGER gata_baseline_embeddings_dimension
    BEFORE INSERT OR UPDATE OF embedding, space_id ON gata_baseline_embeddings
    FOR EACH ROW EXECUTE FUNCTION gata_check_embedding_dimension();

COMMENT ON TABLE gata_baseline_embeddings IS
    'One content vector per baseline chunk and embedding space, made with the space''s document template as gata_chunk_embeddings are, so one query vector serves every index. Searched by an exact scan; it has no vector index.';
COMMENT ON COLUMN gata_baseline_embeddings.space_id IS
    'Embedding space the vector belongs to.';
COMMENT ON COLUMN gata_baseline_embeddings.chunk_id IS
    'Baseline chunk the vector represents.';
COMMENT ON COLUMN gata_baseline_embeddings.embedding IS
    'The vector, normalized when the space is. Its length is checked against the space''s dimension on insert and update.';
COMMENT ON COLUMN gata_baseline_embeddings.created IS
    'When the vector was stored (embedded or copied).';

-- ------------------------------------------------------------------ builds

CREATE TABLE IF NOT EXISTS gata_baseline_builds (
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    level            VARCHAR(10) NOT NULL,
    space_id         SMALLINT NOT NULL
                     REFERENCES gata_embedding_spaces (id) ON DELETE CASCADE,
    builder_version  VARCHAR(40) NOT NULL,
    settings         JSONB NOT NULL,
    chunks           INTEGER NOT NULL,
    embedded         INTEGER NOT NULL,
    reused           INTEGER NOT NULL,
    input_tokens     BIGINT NOT NULL,
    built_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_baseline_builds_pk PRIMARY KEY (ingestion_run_id, level, space_id),
    CONSTRAINT gata_baseline_builds_level_ck CHECK (level IN ('SIMPLE', 'STRUCTURE')),
    CONSTRAINT gata_baseline_builds_settings_ck CHECK (jsonb_typeof(settings) = 'object'),
    CONSTRAINT gata_baseline_builds_counts_ck
        CHECK (embedded >= 0 AND reused >= 0 AND input_tokens >= 0 AND chunks = embedded + reused)
);

COMMENT ON TABLE gata_baseline_builds IS
    'The last build of a run''s baseline level in an embedding space, with what it was built from. A level is rebuilt when its builder version, settings or space differ from the current ones.';
COMMENT ON COLUMN gata_baseline_builds.ingestion_run_id IS
    'Run the level was built for.';
COMMENT ON COLUMN gata_baseline_builds.level IS
    'SIMPLE or STRUCTURE, as gata_baseline_chunks.level.';
COMMENT ON COLUMN gata_baseline_builds.space_id IS
    'Embedding space the vectors were stored in.';
COMMENT ON COLUMN gata_baseline_builds.builder_version IS
    'Version of the chunking rules: SimpleChunker.VERSION, or Chunker.VERSION for STRUCTURE.';
COMMENT ON COLUMN gata_baseline_builds.settings IS
    'What sized and shaped the chunks (JSON object): target and overlap tokens for SIMPLE, the extraction profile and its version for STRUCTURE.';
COMMENT ON COLUMN gata_baseline_builds.chunks IS
    'Chunks the build wrote: embedded + reused. 0 for a document without text.';
COMMENT ON COLUMN gata_baseline_builds.embedded IS
    'Vectors made by calling the model.';
COMMENT ON COLUMN gata_baseline_builds.reused IS
    'Vectors copied from the document''s stored baseline vectors of the same text.';
COMMENT ON COLUMN gata_baseline_builds.input_tokens IS
    'Tokens sent to the embedding model.';
COMMENT ON COLUMN gata_baseline_builds.built_at IS
    'When the build finished.';
