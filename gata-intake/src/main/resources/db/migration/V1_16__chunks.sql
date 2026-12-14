-- GATA chunks and their vectors: what step 30 writes (gata_chunks), what step 70 writes
-- (gata_chunk_embeddings, gata_run_embeddings), and which rows searches see (active).
-- Idempotent: can be run again without errors or duplicates.
--
-- The HNSW index of each embedding space is created by EmbeddingSpaceService when the space is
-- registered, because its dimension is only known then.

-- ---------------------------------------------------------------------------
-- Step catalog
-- ---------------------------------------------------------------------------

INSERT INTO gata_ingestion_steps (id, code, description) VALUES
    (30, 'data_extraction', 'Structured document split into retrieval chunks and stored in gata_chunks'),
    (70, 'data_embedding',  'Chunks embedded into every ACTIVE or BUILDING embedding space after a canary check')
ON CONFLICT (id) DO UPDATE
    SET code        = EXCLUDED.code,
        description = EXCLUDED.description;

-- ---------------------------------------------------------------------------
-- Helpers
-- ---------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION gata_chunk_embed_text(header TEXT, body TEXT) RETURNS TEXT
LANGUAGE sql IMMUTABLE STRICT AS $fn$
SELECT CASE WHEN header = '' THEN body ELSE header || E'\n\n' || body END
$fn$;

COMMENT ON FUNCTION gata_chunk_embed_text(TEXT, TEXT) IS
    'The text a chunk is embedded as: its header, a blank line, and its text; the text alone when there is no header. ChunkText.embedText builds the same string in Java, and embed_sha256 is its hash.';

-- ---------------------------------------------------------------------------
-- Chunks
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_chunks (
    id               UUID PRIMARY KEY DEFAULT uuidv7(),
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    project_id       UUID NOT NULL,
    document_id      UUID NOT NULL,
    ordinal          INTEGER NOT NULL,
    kind             VARCHAR(20) NOT NULL,
    section_no       INTEGER NOT NULL,
    section_path     TEXT NOT NULL DEFAULT '',
    header           TEXT NOT NULL DEFAULT '',
    text             TEXT NOT NULL,
    token_count      INTEGER NOT NULL,
    tokenizer_sha256 CHAR(64) NOT NULL,
    first_page_idx   INTEGER NOT NULL,
    last_page_idx    INTEGER NOT NULL,
    page_labels      TEXT[] NOT NULL DEFAULT '{}',
    element_indexes  INTEGER[] NOT NULL DEFAULT '{}',
    table_id         UUID
                     REFERENCES gata_tables (id) ON DELETE SET NULL,
    embed_sha256     CHAR(64) NOT NULL,
    chunker_version  VARCHAR(20) NOT NULL,
    active           BOOLEAN NOT NULL DEFAULT false,
    tsv              TSVECTOR GENERATED ALWAYS AS (to_tsvector('english', gata_chunk_embed_text(header, text))) STORED,
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_chunks_ordinal_uk UNIQUE (ingestion_run_id, ordinal),
    CONSTRAINT gata_chunks_ordinal_ck CHECK (ordinal > 0),
    CONSTRAINT gata_chunks_kind_ck
        CHECK (kind IN ('TEXT', 'TABLE_DESCRIPTION', 'TABLE_ROWS', 'DRAWING', 'FIGURE')),
    CONSTRAINT gata_chunks_section_ck CHECK (section_no >= 0),
    CONSTRAINT gata_chunks_text_ck CHECK (btrim(text) <> ''),
    CONSTRAINT gata_chunks_tokens_ck CHECK (token_count > 0),
    CONSTRAINT gata_chunks_tokenizer_ck CHECK (tokenizer_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT gata_chunks_pages_ck CHECK (first_page_idx >= 0 AND last_page_idx >= first_page_idx),
    CONSTRAINT gata_chunks_embed_sha_ck
        CHECK (embed_sha256 = encode(sha256(convert_to(gata_chunk_embed_text(header, text), 'UTF8')), 'hex'))
);

-- Step 70 looks up an earlier vector of the same document by the text it embedded.
CREATE INDEX IF NOT EXISTS gata_chunks_reuse_ix
    ON gata_chunks (document_id, embed_sha256);

-- Keyword search covers what searches see: the active runs.
CREATE INDEX IF NOT EXISTS gata_chunks_tsv_ix
    ON gata_chunks USING gin (tsv)
    WHERE active;

-- Part numbers and codes ("MS51957-28") that the English parser splits apart.
CREATE INDEX IF NOT EXISTS gata_chunks_trgm_ix
    ON gata_chunks USING gin (text gin_trgm_ops)
    WHERE active;

CREATE OR REPLACE FUNCTION gata_chunks_fill() RETURNS trigger
LANGUAGE plpgsql AS $fn$
BEGIN
    SELECT d.project_id, d.id, coalesce(d.active_run_id = NEW.ingestion_run_id, false)
    INTO NEW.project_id, NEW.document_id, NEW.active
    FROM gata_ingestion_runs r
    JOIN gata_document_versions v ON v.id = r.version_id
    JOIN gata_documents d ON d.id = v.document_id
    WHERE r.id = NEW.ingestion_run_id;
    RETURN NEW;
END;
$fn$;

COMMENT ON FUNCTION gata_chunks_fill() IS
    'Trigger function that sets a new chunk''s project_id, document_id, and active from its run, so they cannot disagree with the run whatever the inserting code passes. A chunk written for the document''s active run (a refresh of it) is active at once.';

CREATE OR REPLACE TRIGGER gata_chunks_fill
    BEFORE INSERT ON gata_chunks
    FOR EACH ROW EXECUTE FUNCTION gata_chunks_fill();

COMMENT ON TABLE gata_chunks IS
    'Retrieval chunks written by step 30, one row per chunk, in document order. Every attempt of step 30 replaces the run''s chunks. Holds no model output: text, location, token count, and a full-text vector. Vectors are in gata_chunk_embeddings.';
COMMENT ON COLUMN gata_chunks.id IS
    'Chunk id (UUIDv7).';
COMMENT ON COLUMN gata_chunks.ingestion_run_id IS
    'Run that wrote the chunk.';
COMMENT ON COLUMN gata_chunks.project_id IS
    'Project of the run''s document, set by trigger, so searches filter by project without joins.';
COMMENT ON COLUMN gata_chunks.document_id IS
    'Document of the run, set by trigger.';
COMMENT ON COLUMN gata_chunks.ordinal IS
    'Position in the document, from 1. Neighbours of a hit are ordinal - 1 and ordinal + 1 in the same run.';
COMMENT ON COLUMN gata_chunks.kind IS
    'TEXT (packed prose, lists, admonitions, inline tables, layout text, code, equations), TABLE_DESCRIPTION and TABLE_ROWS (from TableRowSerializer), DRAWING (from DrawingTableSerializer), or FIGURE (a figure''s caption with its step 25 description).';
COMMENT ON COLUMN gata_chunks.section_no IS
    'Position of the chunk''s section in StructuredDocument.sections() (depth first, root 0). Chunks of one section share it, so a hit can be expanded to its section.';
COMMENT ON COLUMN gata_chunks.section_path IS
    'Section breadcrumb, for example CHAPTER 6 CORRECTIVE MAINTENANCE > 6-4 GENERAL PROCEDURES; empty for content before the first heading.';
COMMENT ON COLUMN gata_chunks.header IS
    'Document line and breadcrumb embedded with the text (only the document line for table and drawing chunks, which name their own location). Stored apart, so results can show the text alone.';
COMMENT ON COLUMN gata_chunks.text IS
    'The chunk''s content.';
COMMENT ON COLUMN gata_chunks.token_count IS
    'Tokens of gata_chunk_embed_text(header, text) by the tokenizer in tokenizer_sha256, without the model''s special tokens.';
COMMENT ON COLUMN gata_chunks.tokenizer_sha256 IS
    'SHA-256 of the tokenizer.json that counted token_count. A space with another tokenizer must count again before it can rely on token_count.';
COMMENT ON COLUMN gata_chunks.first_page_idx IS
    'First page of the chunk, 0-based.';
COMMENT ON COLUMN gata_chunks.last_page_idx IS
    'Last page of the chunk, 0-based.';
COMMENT ON COLUMN gata_chunks.page_labels IS
    'Printed labels of the chunk''s pages, for example {6-11,6-12}.';
COMMENT ON COLUMN gata_chunks.element_indexes IS
    'MinerU content-list elements the chunk came from.';
COMMENT ON COLUMN gata_chunks.table_id IS
    'gata_tables row of a table or drawing chunk; NULL for other chunks.';
COMMENT ON COLUMN gata_chunks.embed_sha256 IS
    'SHA-256 of gata_chunk_embed_text(header, text), checked by a constraint. Step 70 reuses an earlier vector of the same document with the same hash instead of calling the model.';
COMMENT ON COLUMN gata_chunks.chunker_version IS
    'Version of the chunker''s packing rules that wrote the chunk.';
COMMENT ON COLUMN gata_chunks.active IS
    'True when the run is its document''s active run (gata_documents.active_run_id). Maintained by triggers; searches and their indexes cover active chunks only.';
COMMENT ON COLUMN gata_chunks.tsv IS
    'English full-text vector of header and text, for keyword search.';
COMMENT ON COLUMN gata_chunks.created IS
    'When the chunk was written.';

-- ---------------------------------------------------------------------------
-- Chunk vectors
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_chunk_embeddings (
    space_id   SMALLINT NOT NULL
               REFERENCES gata_embedding_spaces (id) ON DELETE CASCADE,
    chunk_id   UUID NOT NULL
               REFERENCES gata_chunks (id) ON DELETE CASCADE,
    variant    VARCHAR(10) NOT NULL DEFAULT 'CONTENT',
    variant_no SMALLINT NOT NULL DEFAULT 0,
    project_id UUID NOT NULL,
    active     BOOLEAN NOT NULL DEFAULT false,
    embedding  vector NOT NULL,
    created    TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (space_id, chunk_id, variant, variant_no),
    CONSTRAINT gata_chunk_embeddings_variant_ck
        CHECK ((variant = 'CONTENT' AND variant_no = 0) OR (variant = 'QUESTION' AND variant_no > 0))
);

-- Deleting a run's chunks cascades here; without this index every cascade scans the table.
CREATE INDEX IF NOT EXISTS gata_chunk_embeddings_chunk_ix
    ON gata_chunk_embeddings (chunk_id);

CREATE OR REPLACE FUNCTION gata_chunk_embeddings_fill() RETURNS trigger
LANGUAGE plpgsql AS $fn$
BEGIN
    SELECT c.project_id, c.active
    INTO NEW.project_id, NEW.active
    FROM gata_chunks c
    WHERE c.id = NEW.chunk_id;
    RETURN NEW;
END;
$fn$;

COMMENT ON FUNCTION gata_chunk_embeddings_fill() IS
    'Trigger function that copies project_id and active from the vector''s chunk, so the HNSW index can filter by them without a join and they cannot disagree with the chunk.';

CREATE OR REPLACE TRIGGER gata_chunk_embeddings_fill
    BEFORE INSERT ON gata_chunk_embeddings
    FOR EACH ROW EXECUTE FUNCTION gata_chunk_embeddings_fill();

CREATE OR REPLACE TRIGGER gata_chunk_embeddings_dimension
    BEFORE INSERT ON gata_chunk_embeddings
    FOR EACH ROW EXECUTE FUNCTION gata_check_embedding_dimension();

COMMENT ON TABLE gata_chunk_embeddings IS
    'Vectors of chunks, one row per chunk, space, and variant. The column is untyped so every space shares the table; each space has its own partial HNSW index (gata_chunk_embeddings_s<id>_hnsw, WHERE space_id = <id> AND active) that casts to its dimension.';
COMMENT ON COLUMN gata_chunk_embeddings.space_id IS
    'Embedding space the vector belongs to. Vectors of different spaces are never compared.';
COMMENT ON COLUMN gata_chunk_embeddings.chunk_id IS
    'Chunk the vector represents.';
COMMENT ON COLUMN gata_chunk_embeddings.variant IS
    'CONTENT (the chunk''s own text) or QUESTION (a hypothetical question written for the chunk by step 60).';
COMMENT ON COLUMN gata_chunk_embeddings.variant_no IS
    '0 for CONTENT; 1..n for the chunk''s QUESTION vectors.';
COMMENT ON COLUMN gata_chunk_embeddings.project_id IS
    'Copied from the chunk by trigger, for filtering inside the index scan.';
COMMENT ON COLUMN gata_chunk_embeddings.active IS
    'Copied from the chunk and kept in step with it by trigger. The HNSW index holds active rows only, so earlier runs stay stored for rollback without slowing search.';
COMMENT ON COLUMN gata_chunk_embeddings.embedding IS
    'The vector, at full precision, normalized when the space is. Its length is checked against the space''s dimension on insert.';
COMMENT ON COLUMN gata_chunk_embeddings.created IS
    'When the vector was stored (embedded or copied from an earlier run).';

-- ---------------------------------------------------------------------------
-- Embedding record per run
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_run_embeddings (
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    space_id         SMALLINT NOT NULL
                     REFERENCES gata_embedding_spaces (id) ON DELETE CASCADE,
    check_id         UUID NOT NULL
                     REFERENCES gata_embedding_checks (id) ON DELETE CASCADE,
    build_version    VARCHAR(60) NOT NULL,
    started_at       TIMESTAMPTZ NOT NULL,
    finished_at      TIMESTAMPTZ NOT NULL,
    chunks           INTEGER NOT NULL,
    vectors          INTEGER NOT NULL,
    embedded         INTEGER NOT NULL,
    reused           INTEGER NOT NULL,
    input_tokens     BIGINT NOT NULL,
    PRIMARY KEY (ingestion_run_id, space_id),
    CONSTRAINT gata_run_embeddings_counts_ck
        CHECK (chunks >= 0 AND embedded >= 0 AND reused >= 0 AND vectors = embedded + reused AND input_tokens >= 0),
    CONSTRAINT gata_run_embeddings_time_ck CHECK (finished_at >= started_at)
);

COMMENT ON TABLE gata_run_embeddings IS
    'What step 70 did for a run in one embedding space: the canary check it passed, the build, and how many vectors it embedded or reused. Rewritten by every successful attempt. A release export reads it to prove each document was embedded in the release''s space.';
COMMENT ON COLUMN gata_run_embeddings.ingestion_run_id IS
    'Run whose chunks were embedded.';
COMMENT ON COLUMN gata_run_embeddings.space_id IS
    'Space the vectors were stored in.';
COMMENT ON COLUMN gata_run_embeddings.check_id IS
    'Canary check the attempt passed before embedding, which names the server, served model, and build.';
COMMENT ON COLUMN gata_run_embeddings.build_version IS
    'GATA build that ran the attempt.';
COMMENT ON COLUMN gata_run_embeddings.started_at IS
    'When the attempt started embedding into this space.';
COMMENT ON COLUMN gata_run_embeddings.finished_at IS
    'When it finished.';
COMMENT ON COLUMN gata_run_embeddings.chunks IS
    'Chunks of the run.';
COMMENT ON COLUMN gata_run_embeddings.vectors IS
    'Vectors stored for the run in this space; embedded + reused.';
COMMENT ON COLUMN gata_run_embeddings.embedded IS
    'Vectors made by calling the model.';
COMMENT ON COLUMN gata_run_embeddings.reused IS
    'Vectors copied from an earlier run of the same document with the same embed_sha256.';
COMMENT ON COLUMN gata_run_embeddings.input_tokens IS
    'Tokens sent to the model (sum of token_count of the embedded chunks).';

-- ---------------------------------------------------------------------------
-- Active rows follow the document's active run
-- ---------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION gata_documents_active_chunks() RETURNS trigger
LANGUAGE plpgsql AS $fn$
BEGIN
    UPDATE gata_chunks c
    SET active = (c.ingestion_run_id = NEW.active_run_id)
    WHERE c.document_id = NEW.id
      AND c.ingestion_run_id IN (OLD.active_run_id, NEW.active_run_id);

    UPDATE gata_chunk_embeddings e
    SET active = c.active
    FROM gata_chunks c
    WHERE e.chunk_id = c.id
      AND c.document_id = NEW.id
      AND c.ingestion_run_id IN (OLD.active_run_id, NEW.active_run_id)
      AND e.active IS DISTINCT FROM c.active;
    RETURN NULL;
END;
$fn$;

COMMENT ON FUNCTION gata_documents_active_chunks() IS
    'Trigger function that moves active from the document''s previous active run to its new one, on chunks and their vectors, in the transaction that changes active_run_id: when a run completes and when a run is rolled back to by hand.';

CREATE OR REPLACE TRIGGER gata_documents_active_chunks
    AFTER UPDATE OF active_run_id ON gata_documents
    FOR EACH ROW
    WHEN (OLD.active_run_id IS DISTINCT FROM NEW.active_run_id)
    EXECUTE FUNCTION gata_documents_active_chunks();
