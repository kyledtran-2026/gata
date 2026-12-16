-- GATA uploaded-image chunks: step 30 in the step lists of uploaded images.
-- Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- Step lists
-- ---------------------------------------------------------------------------

-- Step 30 writes an uploaded image's step 25 description as its FIGURE chunk, so the image is found
-- by search and gets questions (step 60) and vectors (step 70). The list is rebuilt sorted, so 30
-- lands after 25 whatever else has been changed in it. Existing runs keep the list they copied; a
-- refresh copies the current list, so POST /runs/{id}/refresh?fromStep=30 gives an earlier image
-- its chunk.
UPDATE gata_map_ingestion_steps
SET steps = ARRAY(SELECT DISTINCT s FROM unnest(steps || 30) AS s ORDER BY s)
WHERE ext IN ('png', 'jpg', 'jpeg')
  AND NOT (30 = ANY (steps));

-- ---------------------------------------------------------------------------
-- Step catalog
-- ---------------------------------------------------------------------------

INSERT INTO gata_ingestion_steps (id, code, description) VALUES
    (30, 'data_extraction',
     'Document split into retrieval chunks; an uploaded image becomes a FIGURE chunk of its step 25 description')
ON CONFLICT (id) DO UPDATE
    SET code        = EXCLUDED.code,
        description = EXCLUDED.description;

-- ---------------------------------------------------------------------------
-- Comments
-- ---------------------------------------------------------------------------

COMMENT ON COLUMN gata_chunks.header IS
    'Document line and breadcrumb embedded with the text (only the document line for table and drawing chunks, which name their own location, and for an uploaded image, whose document line is its file name). Stored apart, so results can show the text alone.';
COMMENT ON COLUMN gata_chunks.first_page_idx IS
    'First page of the chunk, 0-based; 0 for an uploaded image, which has no pages.';
COMMENT ON COLUMN gata_chunks.last_page_idx IS
    'Last page of the chunk, 0-based; 0 for an uploaded image, which has no pages.';
COMMENT ON COLUMN gata_chunks.element_indexes IS
    'MinerU content-list elements the chunk came from; {0} for the chunk of an uploaded image, which step 25 describes as element 0.';
