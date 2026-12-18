-- GATA schema 6/10: what the model steps before chunking write: image descriptions (step 300),
-- table pages read again (step 310), and tables with their normalized rows (step 320).

-- ---------------------------------------------------------------------------
-- Images (step 300)
-- ---------------------------------------------------------------------------

CREATE TABLE gata_images (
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
    prompt_version    VARCHAR(64),
    app_version       VARCHAR(64),
    described_at      TIMESTAMPTZ,
    duration_ms       BIGINT,
    output_tokens     INTEGER,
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

CREATE TRIGGER gata_images_updated
    BEFORE UPDATE ON gata_images
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_images IS
    'Images of a run and their vision-model descriptions, written by step 300. One row per image element in the MinerU content list, or one row for an uploaded image.';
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
COMMENT ON COLUMN gata_images.prompt_version IS
    'Fingerprint of the prompts and response schema the description was written with (ImageDescriber.PROMPT_VERSION). NULL when not described.';
COMMENT ON COLUMN gata_images.app_version IS
    'GATA build version that wrote the description, from GET /api/v1/version. NULL when not described.';
COMMENT ON COLUMN gata_images.described_at IS
    'When the description was written. NULL when not described.';
COMMENT ON COLUMN gata_images.duration_ms IS
    'Time spent in the model calls for the image, a retry after a cut-off included, for a description or a failed answer. NULL when no call was made (skipped, copied, file missing).';
COMMENT ON COLUMN gata_images.output_tokens IS
    'For a FAILED image: tokens the model generated in its last call, as the server reported them; equal to the max-tokens setting when the answer was cut off. NULL otherwise.';
COMMENT ON COLUMN gata_images.copied_from_index IS
    'Element whose result this row copies: the same image file used again, or a file of the same small icon (matched by fingerprint). NULL for an image described on its own.';
COMMENT ON COLUMN gata_images.error IS
    'Why describing the image failed.';
COMMENT ON COLUMN gata_images.created IS
    'When the row was created.';
COMMENT ON COLUMN gata_images.updated IS
    'When the row was last updated (maintained by trigger).';

-- ---------------------------------------------------------------------------
-- Table pages read again (step 310)
-- ---------------------------------------------------------------------------

CREATE TABLE gata_table_extractions (
    id                  UUID PRIMARY KEY DEFAULT uuidv7(),
    ingestion_run_id    UUID NOT NULL
                        REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    element_index       INTEGER NOT NULL,
    table_element_index INTEGER NOT NULL,
    page_idx            INTEGER NOT NULL,
    reason              VARCHAR(20) NOT NULL,
    method              VARCHAR(20) NOT NULL,
    image_key           VARCHAR(1024) NOT NULL,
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

-- Step 320 reads a run's extractions by table.
CREATE INDEX gata_table_extractions_table_ix
    ON gata_table_extractions (ingestion_run_id, table_element_index);

CREATE TRIGGER gata_table_extractions_updated
    BEFORE UPDATE ON gata_table_extractions
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_table_extractions IS
    'Table pages read again by step 310, one row per page (MinerU element). Step 320 puts the rows of READ pages into the table before normalizing it. Rows are kept across attempts while the page image, model, and prompt are unchanged.';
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
-- Tables (step 320)
-- ---------------------------------------------------------------------------

CREATE TABLE gata_tables (
    id                   UUID PRIMARY KEY DEFAULT uuidv7(),
    ingestion_run_id     UUID NOT NULL
                         REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    element_index        INTEGER NOT NULL,
    element_indexes      INTEGER[] NOT NULL,
    category             VARCHAR(20) NOT NULL,
    label                VARCHAR(60),
    caption              TEXT,
    section_path         TEXT,
    first_page_idx       INTEGER NOT NULL,
    last_page_idx        INTEGER NOT NULL,
    page_labels          TEXT[] NOT NULL,
    figure_element_index INTEGER,
    titles               JSONB NOT NULL DEFAULT '[]'::jsonb,
    columns              JSONB NOT NULL DEFAULT '[]'::jsonb,
    header_rows          JSONB NOT NULL DEFAULT '[]'::jsonb,
    row_count            INTEGER NOT NULL DEFAULT 0,
    removed_rows         INTEGER NOT NULL DEFAULT 0,
    issues               JSONB NOT NULL DEFAULT '[]'::jsonb,
    reliable             BOOLEAN NOT NULL,
    pages_exact          BOOLEAN NOT NULL,
    content_sha256       CHAR(64) NOT NULL,
    description_status   VARCHAR(10) NOT NULL,
    skip_reason          VARCHAR(40),
    kind                 VARCHAR(30),
    title                TEXT,
    purpose              TEXT,
    summary              TEXT,
    column_notes         JSONB NOT NULL DEFAULT '[]'::jsonb,
    key_terms            JSONB NOT NULL DEFAULT '[]'::jsonb,
    model                VARCHAR(200),
    prompt_version       VARCHAR(64),
    app_version          VARCHAR(64),
    described_at         TIMESTAMPTZ,
    duration_ms          BIGINT,
    output_tokens        INTEGER,
    error                TEXT,
    created              TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated              TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_tables_element_uk UNIQUE (ingestion_run_id, element_index),
    CONSTRAINT gata_tables_element_ck CHECK (element_index >= 0 AND element_index = element_indexes[1]),
    CONSTRAINT gata_tables_pages_ck CHECK (first_page_idx >= 0 AND last_page_idx >= first_page_idx),
    CONSTRAINT gata_tables_category_ck
        CHECK (category IN ('REAL_COMPLETE', 'REAL_INCOMPLETE', 'DRAWING', 'LAYOUT', 'IMAGE_TABLE')),
    CONSTRAINT gata_tables_rows_ck CHECK (row_count >= 0 AND removed_rows >= 0),
    CONSTRAINT gata_tables_status_ck CHECK (description_status IN ('PENDING', 'DESCRIBED', 'SKIPPED', 'FAILED')),
    CONSTRAINT gata_tables_described_ck CHECK (description_status <> 'DESCRIBED' OR summary IS NOT NULL),
    CONSTRAINT gata_tables_skipped_ck CHECK (description_status <> 'SKIPPED' OR skip_reason IS NOT NULL),
    CONSTRAINT gata_tables_failed_ck CHECK (description_status <> 'FAILED' OR error IS NOT NULL),
    CONSTRAINT gata_tables_json_ck CHECK (jsonb_typeof(columns) = 'array' AND jsonb_typeof(header_rows) = 'array'
        AND jsonb_typeof(issues) = 'array' AND jsonb_typeof(column_notes) = 'array'
        AND jsonb_typeof(key_terms) = 'array'),
    CONSTRAINT gata_tables_titles_ck CHECK (jsonb_typeof(titles) = 'array')
);

-- Tables a person or the chat app looks up by printed label ("Table 7-83").
CREATE INDEX gata_tables_label_ix ON gata_tables (ingestion_run_id, label);

CREATE TRIGGER gata_tables_updated
    BEFORE UPDATE ON gata_tables
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_tables IS
    'Tables of a run, written by step 320: every table-like element MinerU found, its category, the normalized grid (rows in gata_table_rows), and the chat model''s description of real tables. A table continued over several pages is one row.';
COMMENT ON COLUMN gata_tables.id IS
    'Table id (UUIDv7).';
COMMENT ON COLUMN gata_tables.ingestion_run_id IS
    'Run the table belongs to. Deleting the run deletes its tables and their rows.';
COMMENT ON COLUMN gata_tables.element_index IS
    'Element index of the first part in the MinerU content list (0-based): the table''s key within the run, used by chunks.';
COMMENT ON COLUMN gata_tables.element_indexes IS
    'Element indexes of all parts, one per page, in page order. The first equals element_index.';
COMMENT ON COLUMN gata_tables.category IS
    'What the table is, as classified before re-extraction: REAL_COMPLETE (data table with MinerU rows on every page), REAL_INCOMPLETE (a page without MinerU rows), DRAWING (title block, legend, parts list, or screen printed as a figure), LAYOUT (one-row or one-column box, or a form), or IMAGE_TABLE (an image read as a table). Rows step 310 read are in gata_table_rows whatever the category.';
COMMENT ON COLUMN gata_tables.label IS
    'Printed label from the caption, for example "Table 7-83" or "Figure 2-57"; NULL when the caption has none.';
COMMENT ON COLUMN gata_tables.caption IS
    'Caption as printed, after captions MinerU misplaced were moved to their block.';
COMMENT ON COLUMN gata_tables.section_path IS
    'Heading path at the table, for example "7-3 Parts List > Lower Stage".';
COMMENT ON COLUMN gata_tables.first_page_idx IS
    'Page of the first part (0-based).';
COMMENT ON COLUMN gata_tables.last_page_idx IS
    'Page of the last part (0-based).';
COMMENT ON COLUMN gata_tables.page_labels IS
    'Printed page labels of the parts, for example {7-217,7-218}.';
COMMENT ON COLUMN gata_tables.figure_element_index IS
    'Element index of the drawing a DRAWING table belongs to: the largest drawing on the table''s page, or else the image with the same figure label and sheet at most 3 pages away. NULL when there is none.';
COMMENT ON COLUMN gata_tables.titles IS
    'Header rows that title the table instead of naming columns, one text each (JSON array of strings): a row spanning the whole width ("Load (pounds)") or a first row identifying the subject ("Rack 0 Slot 5 1756-ENBT ..."). Shown with the columns in descriptions and row chunks.';
COMMENT ON COLUMN gata_tables.columns IS
    'One name per column, from the header rows that name columns, with the extraction profile''s column names applied and repeated names numbered ("USED ON CODE (2)") (JSON array of strings).';
COMMENT ON COLUMN gata_tables.header_rows IS
    'Header rows as printed on the first page, title rows included (JSON array of arrays of strings).';
COMMENT ON COLUMN gata_tables.row_count IS
    'Data rows stored in gata_table_rows.';
COMMENT ON COLUMN gata_tables.removed_rows IS
    'Rows dropped while normalizing: header reprints, "continued" banners, empty rows.';
COMMENT ON COLUMN gata_tables.issues IS
    'Repairs and problems found while normalizing, as a JSON array of objects with a "type": ColumnMismatch (a page with another column count), SplitRowJoined, GroupValueCarried, or CollapsedHeader (a header cell over 120 characters: MinerU fused the headings into one cell).';
COMMENT ON COLUMN gata_tables.reliable IS
    'False when a page''s column count differs from the first page''s or the header is collapsed (see issues); such tables are candidates for re-extraction.';
COMMENT ON COLUMN gata_tables.pages_exact IS
    'True when every row''s page_idx is known; false for tables MinerU merged across pages.';
COMMENT ON COLUMN gata_tables.content_sha256 IS
    'SHA-256 of what the description is written from (caption, section path, titles, columns, rows). A run of step 320 keeps a description whose content is unchanged.';
COMMENT ON COLUMN gata_tables.description_status IS
    'PENDING (to be described), DESCRIBED, SKIPPED (see skip_reason), or FAILED (see error; retried when the step runs again).';
COMMENT ON COLUMN gata_tables.skip_reason IS
    'Why the table is not described: NOT_A_DATA_TABLE (DRAWING or LAYOUT), INCOMPLETE (a REAL_INCOMPLETE page or an IMAGE_TABLE that step 310 has not read), NO_ROWS, or HEADER_COLLAPSED (MinerU fused the header into one cell and step 310 found no reliable grid).';
COMMENT ON COLUMN gata_tables.kind IS
    'Table type chosen by the model: PARTS_LIST, SPECIFICATION, SETTINGS_OR_LIMITS, CONTROLS_AND_INDICATORS, TROUBLESHOOTING, PROCEDURE, REFERENCE_LIST, CROSS_REFERENCE, REVISION_RECORD, FORM, or OTHER.';
COMMENT ON COLUMN gata_tables.title IS
    'Short label for the table, written by the model.';
COMMENT ON COLUMN gata_tables.purpose IS
    'One sentence on what the table is for, written by the model.';
COMMENT ON COLUMN gata_tables.summary IS
    'A few sentences on what the table lists and its scope, written by the model.';
COMMENT ON COLUMN gata_tables.column_notes IS
    'What each column means, as a JSON array of objects {"column", "meaning"}, written by the model.';
COMMENT ON COLUMN gata_tables.key_terms IS
    'Equipment names, systems, and codes the table is about, as a JSON array of strings, for search.';
COMMENT ON COLUMN gata_tables.model IS
    'Chat model that wrote the description, so descriptions from an older model can be found.';
COMMENT ON COLUMN gata_tables.prompt_version IS
    'Fingerprint of the prompts and response schema the description was written with (TableDescriber.PROMPT_VERSION). NULL when not described.';
COMMENT ON COLUMN gata_tables.app_version IS
    'GATA build version that wrote the description, from GET /api/v1/version. NULL when not described.';
COMMENT ON COLUMN gata_tables.described_at IS
    'When the description was written. NULL when not described.';
COMMENT ON COLUMN gata_tables.duration_ms IS
    'Time spent in the model calls for the table, a retry after a cut-off included, for a description or a failed answer. NULL when no call was made.';
COMMENT ON COLUMN gata_tables.output_tokens IS
    'For a FAILED table: tokens the model generated in its last call, as the server reported them; equal to the max-tokens setting when the answer was cut off. NULL otherwise.';
COMMENT ON COLUMN gata_tables.error IS
    'Why describing the table failed.';
COMMENT ON COLUMN gata_tables.created IS
    'When the row was created.';
COMMENT ON COLUMN gata_tables.updated IS
    'When the row was last updated (maintained by trigger).';

CREATE TABLE gata_table_rows (
    table_id UUID NOT NULL
             REFERENCES gata_tables (id) ON DELETE CASCADE,
    row_no   INTEGER NOT NULL,
    page_idx INTEGER,
    cells    JSONB NOT NULL,
    PRIMARY KEY (table_id, row_no),
    CONSTRAINT gata_table_rows_no_ck CHECK (row_no > 0),
    CONSTRAINT gata_table_rows_cells_ck CHECK (jsonb_typeof(cells) = 'array')
);

COMMENT ON TABLE gata_table_rows IS
    'Normalized data rows of a table in gata_tables: header reprints removed, rows cut by page breaks joined. Replaced whenever step 320 runs.';
COMMENT ON COLUMN gata_table_rows.table_id IS
    'Table the row belongs to.';
COMMENT ON COLUMN gata_table_rows.row_no IS
    'Row number within the table, from 1, in reading order across pages.';
COMMENT ON COLUMN gata_table_rows.page_idx IS
    'Page the row is printed on (0-based); NULL when MinerU merged pages and the page is not known.';
COMMENT ON COLUMN gata_table_rows.cells IS
    'Cell texts in column order (JSON array of strings), matching gata_tables.columns. A page with a different column count keeps its own width (see issues).';
