-- GATA table re-extraction: pipeline step 26 and the gata_table_extractions table.
-- Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- Step catalog
-- ---------------------------------------------------------------------------

-- Step 26 reads table pages again that MinerU left without rows, rendered as images, or read
-- unreliably. It runs after image descriptions (25), which find tables MinerU read as images, and
-- before table extraction (27), which normalizes and describes the tables with the rows it found.
INSERT INTO gata_ingestion_steps (id, code, description) VALUES
    (26, 'table_reextraction', 'Table pages without usable MinerU rows read again by the vision model')
    ON CONFLICT (id) DO UPDATE
                            SET code        = EXCLUDED.code,
                            description = EXCLUDED.description;

-- Parsed documents get step 26 before step 27. Existing runs keep their list.
UPDATE gata_map_ingestion_steps
SET steps = ARRAY(SELECT DISTINCT s FROM unnest(steps || 26) AS s ORDER BY s)
WHERE ext IN ('pdf', 'doc', 'docx')
  AND NOT (26 = ANY (steps));

-- ---------------------------------------------------------------------------
-- Extractions
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_table_extractions (
                                                      id                  UUID PRIMARY KEY DEFAULT uuidv7(),
    ingestion_run_id    UUID NOT NULL
    REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    element_index       INTEGER NOT NULL,
    table_element_index INTEGER NOT NULL,
    page_idx            INTEGER NOT NULL,
    reason              VARCHAR(20) NOT NULL,
    method              VARCHAR(20) NOT NULL,
    image_key           TEXT NOT NULL,
    rotation            INTEGER NOT NULL DEFAULT 0,
    status              VARCHAR(10) NOT NULL,
    cells               JSONB NOT NULL DEFAULT '[]'::jsonb,
    row_count           INTEGER NOT NULL DEFAULT 0,
    column_count        INTEGER NOT NULL DEFAULT 0,
    illegible_cells     INTEGER NOT NULL DEFAULT 0,
    padded_rows         INTEGER NOT NULL DEFAULT 0,
    model               VARCHAR(200),
    prompt_version      VARCHAR(64),
    app_version         VARCHAR(64),
    duration_ms         BIGINT,
    output_tokens       INTEGER,
    error               TEXT,
    extracted_at        TIMESTAMPTZ,
    created             TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated             TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_table_extractions_element_uk UNIQUE (ingestion_run_id, element_index),
    CONSTRAINT gata_table_extractions_element_ck CHECK (element_index >= 0 AND table_element_index >= 0),
    CONSTRAINT gata_table_extractions_page_ck CHECK (page_idx >= 0),
    CONSTRAINT gata_table_extractions_reason_ck CHECK (reason IN ('MISSING_ROWS', 'IMAGE_TABLE', 'UNRELIABLE')),
    CONSTRAINT gata_table_extractions_method_ck CHECK (method IN ('VISION', 'TEXT_LAYER')),
    CONSTRAINT gata_table_extractions_rotation_ck CHECK (rotation IN (0, 90, 180, 270)),
    CONSTRAINT gata_table_extractions_status_ck CHECK (status IN ('READ', 'FAILED')),
    CONSTRAINT gata_table_extractions_read_ck CHECK (status <> 'READ' OR row_count > 0),
    CONSTRAINT gata_table_extractions_failed_ck CHECK (status <> 'FAILED' OR error IS NOT NULL),
    CONSTRAINT gata_table_extractions_counts_ck
    CHECK (row_count >= 0 AND column_count >= 0 AND illegible_cells >= 0 AND padded_rows >= 0),
    CONSTRAINT gata_table_extractions_cells_ck CHECK (jsonb_typeof(cells) = 'array')
    );

-- Step 27 reads a run's extractions by table.
CREATE INDEX IF NOT EXISTS gata_table_extractions_table_ix
    ON gata_table_extractions (ingestion_run_id, table_element_index);

CREATE OR REPLACE TRIGGER gata_table_extractions_updated
    BEFORE UPDATE ON gata_table_extractions
                      FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_table_extractions IS
    'Table pages read again by step 26, one row per page (MinerU element). Step 27 puts the rows of READ pages into the table before normalizing it. Rows are kept across attempts while the page image, model, and prompt are unchanged.';
COMMENT ON COLUMN gata_table_extractions.id IS
    'Extraction id (UUIDv7).';
COMMENT ON COLUMN gata_table_extractions.ingestion_run_id IS
    'Run the page belongs to. Deleting the run deletes its extractions.';
COMMENT ON COLUMN gata_table_extractions.element_index IS
    'Element index of the page''s block in the MinerU content list (0-based): a table block, or an image block read as a table.';
COMMENT ON COLUMN gata_table_extractions.table_element_index IS
    'Element index of the table''s first part, the key of the table in gata_tables.element_index.';
COMMENT ON COLUMN gata_table_extractions.page_idx IS
    'Page of the block (0-based).';
COMMENT ON COLUMN gata_table_extractions.reason IS
    'Why the page was read: MISSING_ROWS (a page of a real table without MinerU rows, or rendered as an image), IMAGE_TABLE (an image read as a table), or UNRELIABLE (a page of a table whose MinerU grid has a ColumnMismatch or CollapsedHeader issue).';
COMMENT ON COLUMN gata_table_extractions.method IS
    'How the page was read: VISION (the vision model on the page''s table image) or TEXT_LAYER (characters of the source PDF by position).';
COMMENT ON COLUMN gata_table_extractions.image_key IS
    'Object store key of the image that was read. A row is reused only while the key is unchanged.';
COMMENT ON COLUMN gata_table_extractions.rotation IS
    'Degrees the image was turned clockwise before reading: 90 or 270 for a table printed sideways, else 0.';
COMMENT ON COLUMN gata_table_extractions.status IS
    'READ (cells hold the grid) or FAILED (see error; tried again when the step runs again).';
COMMENT ON COLUMN gata_table_extractions.cells IS
    'The page''s grid as printed, header rows included, as a JSON array of rows, each an array of cell strings of equal length. A cell spanning rows is repeated in each; a cell spanning columns fills the first and leaves the others empty, as MinerU''s HTML does.';
COMMENT ON COLUMN gata_table_extractions.row_count IS
    'Rows in cells, header rows included.';
COMMENT ON COLUMN gata_table_extractions.column_count IS
    'Cells per row.';
COMMENT ON COLUMN gata_table_extractions.illegible_cells IS
    'Cells the model marked [illegible].';
COMMENT ON COLUMN gata_table_extractions.padded_rows IS
    'Rows the model returned short, filled with empty cells on the right.';
COMMENT ON COLUMN gata_table_extractions.model IS
    'Model that read the page, so pages read by an older model can be found.';
COMMENT ON COLUMN gata_table_extractions.prompt_version IS
    'Fingerprint of the prompt and schema the page was read with (TableImageReader.PROMPT_VERSION).';
COMMENT ON COLUMN gata_table_extractions.app_version IS
    'GATA build that read the page.';
COMMENT ON COLUMN gata_table_extractions.duration_ms IS
    'Time spent in model calls for the page, retries included.';
COMMENT ON COLUMN gata_table_extractions.output_tokens IS
    'Tokens the last call generated before it was cut off; NULL unless the read failed at max-tokens.';
COMMENT ON COLUMN gata_table_extractions.error IS
    'Why reading the page failed.';
COMMENT ON COLUMN gata_table_extractions.extracted_at IS
    'When the page was last read.';
COMMENT ON COLUMN gata_table_extractions.created IS
    'When the row was created.';
COMMENT ON COLUMN gata_table_extractions.updated IS
    'When the row was last updated (maintained by trigger).';

-- ---------------------------------------------------------------------------
-- Descriptions wait for re-extraction
-- ---------------------------------------------------------------------------

COMMENT ON COLUMN gata_tables.skip_reason IS
    'Why the table is not described: NOT_A_DATA_TABLE (DRAWING or LAYOUT), INCOMPLETE (a REAL_INCOMPLETE page or an IMAGE_TABLE that step 26 has not read), NO_ROWS, or HEADER_COLLAPSED (MinerU fused the header into one cell and step 26 found no reliable grid).';
COMMENT ON COLUMN gata_tables.category IS
    'What the table is, as classified before re-extraction: REAL_COMPLETE (data table with MinerU rows on every page), REAL_INCOMPLETE (a page without MinerU rows), DRAWING (title block, legend, parts list, or screen printed as a figure), LAYOUT (one-row or one-column box, or a form), or IMAGE_TABLE (an image read as a table). Rows step 26 read are in gata_table_rows whatever the category.';