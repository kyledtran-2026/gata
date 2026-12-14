-- GATA image descriptions: pipeline step 25 and the gata_images table.
-- Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- Step catalog
-- ---------------------------------------------------------------------------

-- Step 25 runs right after MinerU (20) because it needs nothing else, and before chunking (30) so
-- chunks can include image descriptions. Step 50 keeps the summaries.
INSERT INTO gata_ingestion_steps (id, code, description) VALUES
                                                             (25, 'image_description', 'Images described by the vision model and stored in gata_images'),
                                                             (50, 'data_enrichment',   'Document, chapter, and section summaries')
    ON CONFLICT (id) DO UPDATE
                            SET code        = EXCLUDED.code,
                            description = EXCLUDED.description;

-- Add step 25 to the step lists of every type that has images: after 20 for parsed documents,
-- after 10 for uploaded images (which skip MinerU and are described directly). The list is rebuilt
-- sorted, so it stays ascending whatever else has been changed in it. Existing runs keep the list
-- they copied when they were created.
UPDATE gata_map_ingestion_steps
SET steps = ARRAY(SELECT DISTINCT s FROM unnest(steps || 25) AS s ORDER BY s)
WHERE ext IN ('pdf', 'doc', 'docx', 'png', 'jpg', 'jpeg')
  AND NOT (25 = ANY (steps));

-- ---------------------------------------------------------------------------
-- Images
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_images (
                                           id                UUID PRIMARY KEY DEFAULT uuidv7(),
    ingestion_run_id  UUID NOT NULL
    REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    element_index     INTEGER NOT NULL,
    image_key         VARCHAR(1024) NOT NULL,
    page_idx          INTEGER,
    bbox              JSONB,
    caption           TEXT,
    footnote          TEXT,
    section_path      TEXT,
    status            VARCHAR(10) NOT NULL,
    skip_reason       VARCHAR(40),
    width             INTEGER,
    height            INTEGER,
    kind              VARCHAR(20),
    decorative        BOOLEAN,
    title             TEXT,
    description       TEXT,
    visible_text      TEXT,
    labels            JSONB NOT NULL DEFAULT '[]'::jsonb,
    model             VARCHAR(200),
    duration_ms       BIGINT,
    copied_from_index INTEGER,
    error             TEXT,
    created           TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_images_element_uk UNIQUE (ingestion_run_id, element_index),
    CONSTRAINT gata_images_element_ck CHECK (element_index >= 0),
    CONSTRAINT gata_images_status_ck CHECK (status IN ('DESCRIBED', 'SKIPPED', 'FAILED')),
    CONSTRAINT gata_images_described_ck CHECK (status <> 'DESCRIBED' OR description IS NOT NULL),
    CONSTRAINT gata_images_skipped_ck CHECK (status <> 'SKIPPED' OR skip_reason IS NOT NULL),
    CONSTRAINT gata_images_failed_ck CHECK (status <> 'FAILED' OR error IS NOT NULL),
    CONSTRAINT gata_images_labels_ck CHECK (jsonb_typeof(labels) = 'array')
    );

CREATE OR REPLACE TRIGGER gata_images_updated
    BEFORE UPDATE ON gata_images
                      FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_images IS
    'Images of a run and their vision-model descriptions, written by step 25. One row per image element in the MinerU content list, or one row for an uploaded image.';
COMMENT ON COLUMN gata_images.id IS
    'Image row id (UUIDv7).';
COMMENT ON COLUMN gata_images.ingestion_run_id IS
    'Run the image belongs to. Deleting the run deletes its images.';
COMMENT ON COLUMN gata_images.element_index IS
    'Position of the image element in the MinerU content list (0-based), so chunks can refer to it. 0 for an uploaded image.';
COMMENT ON COLUMN gata_images.image_key IS
    'Bucket-relative object key of the image file.';
COMMENT ON COLUMN gata_images.page_idx IS
    'Page of the image as MinerU reports it (0-based). NULL for an uploaded image.';
COMMENT ON COLUMN gata_images.bbox IS
    'Bounding box as MinerU reports it, a JSON array [x0, y0, x1, y1]. NULL for an uploaded image.';
COMMENT ON COLUMN gata_images.caption IS
    'Caption MinerU linked to the image, if any.';
COMMENT ON COLUMN gata_images.footnote IS
    'Footnote MinerU linked to the image, if any.';
COMMENT ON COLUMN gata_images.section_path IS
    'Heading path at the image, for example "2 Installation > 2.1 Cabling".';
COMMENT ON COLUMN gata_images.status IS
    'DESCRIBED (description written), SKIPPED (not sent to the model, see skip_reason), or FAILED (see error; retried when the step runs again).';
COMMENT ON COLUMN gata_images.skip_reason IS
    'Why the image was not sent to the model, for example TOO_SMALL.';
COMMENT ON COLUMN gata_images.width IS
    'Width in pixels; NULL if the image header could not be read.';
COMMENT ON COLUMN gata_images.height IS
    'Height in pixels; NULL if the image header could not be read.';
COMMENT ON COLUMN gata_images.kind IS
    'Image category chosen by the model: DIAGRAM, SCHEMATIC, DRAWING, CHART, TABLE, PHOTO, SCREENSHOT, TEXT, ICON_OR_LOGO, or OTHER.';
COMMENT ON COLUMN gata_images.decorative IS
    'True when the model judged the image to carry no technical information (logo, icon, ornament).';
COMMENT ON COLUMN gata_images.title IS
    'Short label for the image, written by the model.';
COMMENT ON COLUMN gata_images.description IS
    'What the image shows and what it is for, written by the model.';
COMMENT ON COLUMN gata_images.visible_text IS
    'Legible text, labels, numbers, and units in the image, one item per line, transcribed by the model.';
COMMENT ON COLUMN gata_images.labels IS
    'Callouts and what they point to, as a JSON array of strings, for example ["C: power connector"].';
COMMENT ON COLUMN gata_images.model IS
    'Vision model that wrote the description, so descriptions from an older model can be found.';
COMMENT ON COLUMN gata_images.duration_ms IS
    'Time spent in the model call. NULL when no call was made.';
COMMENT ON COLUMN gata_images.copied_from_index IS
    'element_index of the row this result was copied from, when the same image file appears more than once in the document. NULL when the image was processed itself.';
COMMENT ON COLUMN gata_images.error IS
    'Why describing the image failed.';
COMMENT ON COLUMN gata_images.created IS
    'When the row was created.';
COMMENT ON COLUMN gata_images.updated IS
    'When the row was last updated (maintained by trigger).';