-- GATA model failure records: every failed model call for an item, with the request as sent and
-- what came back, so it can be sent again to the same model or another one.
-- Idempotent: can be run again without errors or duplicates.

CREATE TABLE IF NOT EXISTS gata_llm_failures (
    id               UUID PRIMARY KEY DEFAULT uuidv7(),
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    step             INTEGER NOT NULL
                     REFERENCES gata_ingestion_steps (id),
    item_type        VARCHAR(20) NOT NULL,
    item_key         TEXT NOT NULL,
    item_label       TEXT NOT NULL,
    chunk_id         UUID
                     REFERENCES gata_chunks (id) ON DELETE CASCADE,
    element_index    INTEGER,
    page_idx         INTEGER,
    call_no          SMALLINT NOT NULL,
    kind             VARCHAR(20) NOT NULL,
    error            TEXT NOT NULL,
    model            VARCHAR(200) NOT NULL,
    prompt_version   VARCHAR(64) NOT NULL,
    server           VARCHAR(500) NOT NULL,
    request          JSONB NOT NULL,
    images           JSONB NOT NULL DEFAULT '{}'::jsonb,
    response         JSONB,
    duration_ms      BIGINT NOT NULL,
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_llm_failures_item_type_ck CHECK (item_type IN ('CHUNK', 'IMAGE', 'TABLE', 'TABLE_PAGE')),
    CONSTRAINT gata_llm_failures_chunk_ck CHECK ((item_type = 'CHUNK') = (chunk_id IS NOT NULL)),
    CONSTRAINT gata_llm_failures_call_no_ck CHECK (call_no > 0),
    CONSTRAINT gata_llm_failures_kind_ck
        CHECK (kind IN ('TRUNCATED', 'INVALID_JSON', 'NO_USABLE_ANSWER', 'REJECTED', 'TIMED_OUT')),
    CONSTRAINT gata_llm_failures_item_call_uk UNIQUE (ingestion_run_id, step, item_key, call_no),
    CONSTRAINT gata_llm_failures_request_ck CHECK (jsonb_typeof(request) = 'object'),
    CONSTRAINT gata_llm_failures_images_ck CHECK (jsonb_typeof(images) = 'object'),
    CONSTRAINT gata_llm_failures_response_ck CHECK (response IS NULL OR jsonb_typeof(response) = 'object'),
    CONSTRAINT gata_llm_failures_duration_ck CHECK (duration_ms >= 0)
);

-- The unique constraint's index serves lookups by run and step, and by run, step and item.
CREATE INDEX IF NOT EXISTS gata_llm_failures_chunk_ix
    ON gata_llm_failures (chunk_id)
    WHERE chunk_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS gata_llm_failures_analysis_ix
    ON gata_llm_failures (step, kind, model);

COMMENT ON TABLE gata_llm_failures IS
    'Model calls that failed for an item (a chunk, image, table, or table page), one row per call, with the request as sent and what came back, so anyone can send it again to the same model or another. Holds what is still failed: the step deletes an item''s rows when the item succeeds and replaces them when it fails again. Deleted with the run, and with the chunk for CHUNK items. Read through GET /api/v1/runs/{runId}/llm-failures.';
COMMENT ON COLUMN gata_llm_failures.id IS
    'Failure id (UUIDv7, so ordering by id is ordering by time).';
COMMENT ON COLUMN gata_llm_failures.ingestion_run_id IS
    'Run the item belongs to.';
COMMENT ON COLUMN gata_llm_failures.step IS
    'Step that made the call, for example 60 for questions.';
COMMENT ON COLUMN gata_llm_failures.item_type IS
    'CHUNK, IMAGE, TABLE, or TABLE_PAGE.';
COMMENT ON COLUMN gata_llm_failures.item_key IS
    'The item''s id within the run, stable across attempts and refreshes: the chunk id for CHUNK, element:<index> for IMAGE and TABLE, table:<id>:page:<idx> for TABLE_PAGE.';
COMMENT ON COLUMN gata_llm_failures.item_label IS
    'The item as people find it in the document, for example chunk 42 "3.2 Hydraulic reservoir" ("Remove the four bolts...").';
COMMENT ON COLUMN gata_llm_failures.chunk_id IS
    'The chunk, for CHUNK items; NULL otherwise. Deleting the chunk (a refresh from chunking) deletes its rows.';
COMMENT ON COLUMN gata_llm_failures.element_index IS
    'Content-list element of an IMAGE or TABLE item; NULL otherwise.';
COMMENT ON COLUMN gata_llm_failures.page_idx IS
    '0-based page of the item, when it has one.';
COMMENT ON COLUMN gata_llm_failures.call_no IS
    'Which call of the item''s attempt failed: 1 for the first, 2 for the retry with another seed after a cut-off.';
COMMENT ON COLUMN gata_llm_failures.kind IS
    'TRUNCATED (cut off at max_tokens), INVALID_JSON, NO_USABLE_ANSWER (valid JSON the step could not use), REJECTED (a 4xx or an empty answer), or TIMED_OUT (GATA''s request-timeout or a gateway''s 504).';
COMMENT ON COLUMN gata_llm_failures.error IS
    'The error as the step reported it.';
COMMENT ON COLUMN gata_llm_failures.model IS
    'Model name the request was sent to (the request''s model field).';
COMMENT ON COLUMN gata_llm_failures.prompt_version IS
    'Fingerprint of the step''s prompts and schema, as stored with the item''s results.';
COMMENT ON COLUMN gata_llm_failures.server IS
    'Base URL of the server the request went to, including /v1.';
COMMENT ON COLUMN gata_llm_failures.request IS
    'The /chat/completions body exactly as sent (seed and temperature of a retry included), with each inline image replaced by a placeholder gata-image:sha256:<hex> listed in images.';
COMMENT ON COLUMN gata_llm_failures.images IS
    'The images the request''s placeholders stand for, as a JSON object: placeholder -> {"key": object key, "mimeType": ..., "bytes": size}. Empty for text calls. The API puts the images back into the request.';
COMMENT ON COLUMN gata_llm_failures.response IS
    'The first choice as returned: finishReason, promptTokens, completionTokens, and the whole content and reasoningContent. NULL when nothing came back (timeout, connection or HTTP error).';
COMMENT ON COLUMN gata_llm_failures.duration_ms IS
    'From sending the request to having the response or the error.';
COMMENT ON COLUMN gata_llm_failures.created IS
    'When the call failed.';
