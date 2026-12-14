-- Images that come with a chunk when it is retrieved: the figure a FIGURE chunk describes, figures
-- whose element is in a chunk (a caption in the text, an image read as a table), the drawing of a
-- drawing table, and figures the chunk's text names ("see Figure 3-5"). Read by search results and
-- by the release export, so both show the same pictures.
-- Idempotent: can be run again without errors or duplicates.

CREATE OR REPLACE VIEW gata_chunk_images AS
WITH links AS (
    -- The chunk's own elements. A FIGURE chunk's element is the figure it describes.
    SELECT c.id AS chunk_id,
           c.ingestion_run_id,
           e.element_index,
           CASE WHEN c.kind = 'FIGURE' THEN 'DESCRIBES' ELSE 'CONTAINS' END AS via,
           CASE WHEN c.kind = 'FIGURE' THEN 1 ELSE 2 END AS via_rank
    FROM gata_chunks c
    CROSS JOIN LATERAL unnest(c.element_indexes) AS e (element_index)
    UNION ALL
    -- A drawing table's chunks hold the table's elements; the drawing is a separate image.
    SELECT c.id, c.ingestion_run_id, t.figure_element_index, 'DRAWING', 2
    FROM gata_chunks c
    JOIN gata_tables t ON t.id = c.table_id
    WHERE c.kind = 'DRAWING'
      AND t.figure_element_index IS NOT NULL
    UNION ALL
    -- Figures the text names, resolved within the chunk's own document by step 30.
    SELECT r.chunk_id, c.ingestion_run_id, r.target_element_index, 'REFERENCES', 3
    FROM gata_chunk_references r
    JOIN gata_chunks c ON c.id = r.chunk_id
    WHERE r.kind = 'FIGURE'
      AND r.target_element_index IS NOT NULL
)
SELECT DISTINCT ON (l.chunk_id, i.id)
       l.chunk_id,
       i.id AS image_id,
       l.ingestion_run_id,
       i.element_index,
       l.via,
       l.via_rank,
       i.image_key,
       i.page_idx,
       i.caption,
       i.title,
       i.kind,
       i.width,
       i.height
FROM links l
JOIN gata_images i ON i.ingestion_run_id = l.ingestion_run_id
                  AND i.element_index = l.element_index
WHERE i.status <> 'SKIPPED'
  AND i.decorative IS NOT TRUE
ORDER BY l.chunk_id, i.id, l.via_rank;

COMMENT ON VIEW gata_chunk_images IS
    'Images that come with a chunk, once per chunk and image at the strongest link: DESCRIBES (a FIGURE chunk''s own figure), CONTAINS (an image element in the chunk: a caption in the text, an image read as a table), DRAWING (the drawing of a drawing table), REFERENCES (a figure the text names, in the same document). Skipped images (too small) and decorative ones are left out; FAILED images are kept, since the picture is still worth showing without a description. Read by search results and the release export.';
COMMENT ON COLUMN gata_chunk_images.chunk_id IS
    'Chunk the image comes with.';
COMMENT ON COLUMN gata_chunk_images.image_id IS
    'gata_images row of the image.';
COMMENT ON COLUMN gata_chunk_images.ingestion_run_id IS
    'Run of the chunk and the image.';
COMMENT ON COLUMN gata_chunk_images.element_index IS
    'MinerU element of the image; orders a chunk''s images in document order.';
COMMENT ON COLUMN gata_chunk_images.via IS
    'How the chunk links to the image: DESCRIBES, CONTAINS, DRAWING, or REFERENCES.';
COMMENT ON COLUMN gata_chunk_images.via_rank IS
    'Strength of the link, 1 strongest (DESCRIBES), 2 (CONTAINS, DRAWING), 3 (REFERENCES); orders a chunk''s images and picks the link when an image is reached more than one way.';
COMMENT ON COLUMN gata_chunk_images.image_key IS
    'Bucket-relative object key of the image file. Served by GET /api/v1/images/{id}; not returned to clients.';
COMMENT ON COLUMN gata_chunk_images.page_idx IS
    'Page of the image (0-based); NULL for an uploaded image.';
COMMENT ON COLUMN gata_chunk_images.caption IS
    'Caption MinerU linked to the image, if any.';
COMMENT ON COLUMN gata_chunk_images.title IS
    'Short label written by the vision model; NULL when the image was not described.';
COMMENT ON COLUMN gata_chunk_images.kind IS
    'Image category chosen by the vision model (DIAGRAM, SCHEMATIC, PHOTO, ...); NULL when not described.';
COMMENT ON COLUMN gata_chunk_images.width IS
    'Width in pixels, if known.';
COMMENT ON COLUMN gata_chunk_images.height IS
    'Height in pixels, if known.';
