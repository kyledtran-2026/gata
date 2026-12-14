-- Step 50 writes a one-sentence context line per chunk into the chunk's header, so it is embedded
-- and keyword-indexed with the chunk. gata_chunk_contexts keeps each line and the header it extends.

INSERT INTO gata_ingestion_steps (id, code, description) VALUES
    (50, 'data_enrichment', 'Context lines: one model-written sentence per chunk placing it in its document, added to the chunk header')
ON CONFLICT (id) DO UPDATE
    SET code        = EXCLUDED.code,
        description = EXCLUDED.description;

CREATE TABLE IF NOT EXISTS gata_chunk_contexts (
    chunk_id         UUID PRIMARY KEY
                     REFERENCES gata_chunks (id) ON DELETE CASCADE,
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    base_header      TEXT NOT NULL,
    base_sha256      CHAR(64) NOT NULL,
    status           VARCHAR(10) NOT NULL,
    context          TEXT,
    model            VARCHAR(200) NOT NULL,
    prompt_version   VARCHAR(20) NOT NULL,
    error            TEXT,
    reused_from      UUID,
    duration_ms      BIGINT NOT NULL DEFAULT 0,
    output_tokens    INTEGER,
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_chunk_contexts_status_ck CHECK (status IN ('DONE', 'FAILED')),
    CONSTRAINT gata_chunk_contexts_context_ck
        CHECK ((status = 'DONE') = (context IS NOT NULL AND btrim(context) <> '')),
    CONSTRAINT gata_chunk_contexts_error_ck CHECK ((status = 'FAILED') = (error IS NOT NULL)),
    CONSTRAINT gata_chunk_contexts_sha_ck CHECK (base_sha256 ~ '^[0-9a-f]{64}$')
);

-- Reuse: a line of an earlier chunk with the same base header and text.
CREATE INDEX IF NOT EXISTS gata_chunk_contexts_base_ix
    ON gata_chunk_contexts (base_sha256);
CREATE INDEX IF NOT EXISTS gata_chunk_contexts_run_ix
    ON gata_chunk_contexts (ingestion_run_id);

COMMENT ON TABLE gata_chunk_contexts IS
    'Context lines of step 50: one model-written sentence per selected chunk ("Steps 8 to 14 of removing the PME hinge assembly"). A DONE line is the last row of the chunk''s header, so it is embedded and keyword-indexed with the chunk. Deleted with the chunk; step 50 removes a line by restoring base_header.';
COMMENT ON COLUMN gata_chunk_contexts.chunk_id IS
    'Chunk the line belongs to.';
COMMENT ON COLUMN gata_chunk_contexts.ingestion_run_id IS
    'Run of the chunk.';
COMMENT ON COLUMN gata_chunk_contexts.base_header IS
    'The chunk''s header as step 30 wrote it, without the line: what the header goes back to when the line is removed or fails.';
COMMENT ON COLUMN gata_chunk_contexts.base_sha256 IS
    'SHA-256 of base_header and text as embedded (gata_chunk_embed_text). A later run''s chunk with the same value gets a copy of the line instead of a model call.';
COMMENT ON COLUMN gata_chunk_contexts.status IS
    'DONE: the line is in the header. FAILED: the answer was unusable or too long; the header is base_header, and the next execution of step 50 tries again.';
COMMENT ON COLUMN gata_chunk_contexts.context IS
    'The line; NULL when FAILED.';
COMMENT ON COLUMN gata_chunk_contexts.model IS
    'Chat model that wrote the line (or the copied one).';
COMMENT ON COLUMN gata_chunk_contexts.prompt_version IS
    'Fingerprint of the prompt and schema (ContextPrompt.VERSION); a STALE refresh redoes lines of another version.';
COMMENT ON COLUMN gata_chunk_contexts.error IS
    'Why a FAILED line failed.';
COMMENT ON COLUMN gata_chunk_contexts.reused_from IS
    'Chunk of an earlier run whose line was copied; NULL when the model was called. No foreign key: the earlier run may be deleted.';
COMMENT ON COLUMN gata_chunk_contexts.duration_ms IS
    'Time in the model call, a retry included; 0 for a copy.';
COMMENT ON COLUMN gata_chunk_contexts.output_tokens IS
    'Tokens the model generated, reasoning included, when the server reported them.';
COMMENT ON COLUMN gata_chunk_contexts.created IS
    'When the line was written; an ALL refresh redoes lines written before it was requested.';
