-- GATA tables: pipeline step 27, the gata_tables and gata_table_rows tables, and step timing views.
-- Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- Step catalog
-- ---------------------------------------------------------------------------

-- Table work runs as step 27: after image descriptions (25), whose results tell tables MinerU read
-- as images apart, and before chunking (30), which serializes the stored rows into chunks.
-- Step 40 is removed: its slot after chunking was too late for that.
DO $do$
BEGIN
    UPDATE gata_map_ingestion_steps
    SET steps = array_remove(steps, 40)
    WHERE 40 = ANY (steps);

    -- Runs not standing on step 40 drop it from their copied list; a run on it keeps it and needs
    -- a retrigger after the upgrade.
    UPDATE gata_ingestion_runs
    SET steps = array_remove(steps, 40)
    WHERE 40 = ANY (steps) AND current_step <> 40;

    IF NOT EXISTS (SELECT 1 FROM gata_ingestion_runs WHERE current_step = 40 OR hold_after_step = 40)
       AND NOT EXISTS (SELECT 1 FROM gata_project_ingestion_settings WHERE hold_after_step = 40) THEN
        DELETE FROM gata_ingestion_steps WHERE id = 40;
    ELSE
        -- Still referenced: free the code for step 27.
        UPDATE gata_ingestion_steps
        SET code = 'table_extraction_40', description = 'Removed; table work runs in step 27'
        WHERE id = 40;
    END IF;
END;
$do$;

INSERT INTO gata_ingestion_steps (id, code, description) VALUES
    (27, 'table_extraction', 'Tables classified, normalized, described by the chat model, and stored in gata_tables')
ON CONFLICT (id) DO UPDATE
    SET code        = EXCLUDED.code,
        description = EXCLUDED.description;

-- Parsed documents get step 27 after step 25. Images have no tables. Existing runs keep their list.
UPDATE gata_map_ingestion_steps
SET steps = ARRAY(SELECT DISTINCT s FROM unnest(steps || 27) AS s ORDER BY s)
WHERE ext IN ('pdf', 'doc', 'docx')
  AND NOT (27 = ANY (steps));

-- ---------------------------------------------------------------------------
-- Tables
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_tables (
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
    duration_ms          BIGINT,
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
        AND jsonb_typeof(key_terms) = 'array')
);

-- Tables a person or the chat app looks up by printed label ("Table 7-83").
CREATE INDEX IF NOT EXISTS gata_tables_label_ix ON gata_tables (ingestion_run_id, label);

CREATE OR REPLACE TRIGGER gata_tables_updated
    BEFORE UPDATE ON gata_tables
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_tables IS
    'Tables of a run, written by step 27: every table-like element MinerU found, its category, the normalized grid (rows in gata_table_rows), and the chat model''s description of real tables. A table continued over several pages is one row.';
COMMENT ON COLUMN gata_tables.id IS
    'Table id (UUIDv7).';
COMMENT ON COLUMN gata_tables.ingestion_run_id IS
    'Run the table belongs to. Deleting the run deletes its tables and their rows.';
COMMENT ON COLUMN gata_tables.element_index IS
    'Element index of the first part in the MinerU content list (0-based): the table''s key within the run, used by chunks.';
COMMENT ON COLUMN gata_tables.element_indexes IS
    'Element indexes of all parts, one per page, in page order. The first equals element_index.';
COMMENT ON COLUMN gata_tables.category IS
    'REAL_COMPLETE (data table with rows on every page), REAL_INCOMPLETE (a page without rows), DRAWING (title block, legend, parts list, or screen printed as a figure), LAYOUT (one-row or one-column box), or IMAGE_TABLE (an image the vision model saw as a table; no rows).';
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
    'Element index of the drawing a DRAWING table belongs to, when the drawing is on the same page.';
COMMENT ON COLUMN gata_tables.columns IS
    'One name per column, from all header rows (JSON array of strings).';
COMMENT ON COLUMN gata_tables.header_rows IS
    'Header rows as printed on the first page (JSON array of arrays of strings).';
COMMENT ON COLUMN gata_tables.row_count IS
    'Data rows stored in gata_table_rows.';
COMMENT ON COLUMN gata_tables.removed_rows IS
    'Rows dropped while normalizing: header reprints, "continued" banners, empty rows.';
COMMENT ON COLUMN gata_tables.issues IS
    'Repairs and problems found while normalizing, as a JSON array of objects with a "type": ColumnMismatch, SplitRowJoined, GroupValueCarried.';
COMMENT ON COLUMN gata_tables.reliable IS
    'False when a page''s column count differs from the first page''s; those pages are candidates for re-extraction.';
COMMENT ON COLUMN gata_tables.pages_exact IS
    'True when every row''s page_idx is known; false for tables MinerU merged across pages.';
COMMENT ON COLUMN gata_tables.content_sha256 IS
    'SHA-256 of what the description is written from (caption, section path, columns, rows). A run of step 27 keeps a description whose content is unchanged.';
COMMENT ON COLUMN gata_tables.description_status IS
    'PENDING (to be described), DESCRIBED, SKIPPED (see skip_reason), or FAILED (see error; retried when the step runs again).';
COMMENT ON COLUMN gata_tables.skip_reason IS
    'Why the table is not described: NOT_A_DATA_TABLE (category other than REAL_*), INCOMPLETE (REAL_INCOMPLETE, described after re-extraction), or NO_ROWS.';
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
COMMENT ON COLUMN gata_tables.duration_ms IS
    'Time spent in the model call. NULL when no call was made.';
COMMENT ON COLUMN gata_tables.error IS
    'Why describing the table failed.';
COMMENT ON COLUMN gata_tables.created IS
    'When the row was created.';
COMMENT ON COLUMN gata_tables.updated IS
    'When the row was last updated (maintained by trigger).';

CREATE TABLE IF NOT EXISTS gata_table_rows (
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
    'Normalized data rows of a table in gata_tables: header reprints removed, rows cut by page breaks joined. Replaced whenever step 27 runs.';
COMMENT ON COLUMN gata_table_rows.table_id IS
    'Table the row belongs to.';
COMMENT ON COLUMN gata_table_rows.row_no IS
    'Row number within the table, from 1, in reading order across pages.';
COMMENT ON COLUMN gata_table_rows.page_idx IS
    'Page the row is printed on (0-based); NULL when MinerU merged pages and the page is not known.';
COMMENT ON COLUMN gata_table_rows.cells IS
    'Cell texts in column order (JSON array of strings), matching gata_tables.columns. A page with a different column count keeps its own width (see issues).';

-- ---------------------------------------------------------------------------
-- Step timing
-- ---------------------------------------------------------------------------

-- Views over gata_ingestion_step_log, which already has one row per attempt with its start and
-- end. Durations of attempts still RUNNING count up to now(), so a step in progress shows its time
-- so far. Times are kept as intervals; extract(epoch FROM ...) gives seconds.

CREATE OR REPLACE VIEW gata_run_step_times AS
SELECT l.run_id,
       d.id                                                                 AS document_id,
       d.project_id,
       d.original_filename,
       v.version_no,
       r.run_no,
       l.step,
       s.code                                                               AS step_code,
       count(*)                                                             AS attempts,
       count(*) FILTER (WHERE l.status = 'FAILED')                          AS failed_attempts,
       bool_or(l.status = 'RUNNING')                                        AS running,
       sum(coalesce(l.finished_at, now()) - l.started_at)                   AS total_time,
       sum(l.finished_at - l.started_at) FILTER (WHERE l.status = 'DONE')   AS done_time,
       min(l.started_at)                                                    AS first_started,
       max(l.finished_at)                                                   AS last_finished
FROM gata_ingestion_step_log l
JOIN gata_ingestion_steps s ON s.id = l.step
JOIN gata_ingestion_runs r ON r.id = l.run_id
JOIN gata_document_versions v ON v.id = r.version_id
JOIN gata_documents d ON d.id = v.document_id
GROUP BY l.run_id, d.id, d.project_id, d.original_filename, v.version_no, r.run_no, l.step, s.code;

COMMENT ON VIEW gata_run_step_times IS
    'Time each step of each run took, from gata_ingestion_step_log: one row per run and step, all attempts together.';
COMMENT ON COLUMN gata_run_step_times.run_id IS
    'Run.';
COMMENT ON COLUMN gata_run_step_times.document_id IS
    'Document of the run.';
COMMENT ON COLUMN gata_run_step_times.project_id IS
    'Project of the document.';
COMMENT ON COLUMN gata_run_step_times.original_filename IS
    'File name as uploaded.';
COMMENT ON COLUMN gata_run_step_times.version_no IS
    'Document version the run processes.';
COMMENT ON COLUMN gata_run_step_times.run_no IS
    'Run number within the version.';
COMMENT ON COLUMN gata_run_step_times.step IS
    'Step id.';
COMMENT ON COLUMN gata_run_step_times.step_code IS
    'Step code, for example table_extraction.';
COMMENT ON COLUMN gata_run_step_times.attempts IS
    'Attempts made, including failed and retried ones.';
COMMENT ON COLUMN gata_run_step_times.failed_attempts IS
    'Attempts that failed, including those whose worker lost its lease.';
COMMENT ON COLUMN gata_run_step_times.running IS
    'True while an attempt of the step is running.';
COMMENT ON COLUMN gata_run_step_times.total_time IS
    'Time spent in all attempts; a running attempt counts up to now.';
COMMENT ON COLUMN gata_run_step_times.done_time IS
    'Time of the attempt that finished the step; NULL until it is done.';
COMMENT ON COLUMN gata_run_step_times.first_started IS
    'When the first attempt started.';
COMMENT ON COLUMN gata_run_step_times.last_finished IS
    'When the last finished attempt ended; NULL while only a running attempt exists.';

CREATE OR REPLACE VIEW gata_run_times AS
SELECT r.id                                                                 AS run_id,
       d.id                                                                 AS document_id,
       d.project_id,
       d.original_filename,
       v.version_no,
       r.run_no,
       r.current_step,
       r.step_status,
       r.created,
       r.completed_at,
       coalesce(r.completed_at, now()) - r.created                          AS wall_clock,
       coalesce(sum(coalesce(l.finished_at, now()) - l.started_at), interval '0')
                                                                            AS in_steps,
       (coalesce(r.completed_at, now()) - r.created)
           - coalesce(sum(coalesce(l.finished_at, now()) - l.started_at), interval '0')
                                                                            AS waiting
FROM gata_ingestion_runs r
JOIN gata_document_versions v ON v.id = r.version_id
JOIN gata_documents d ON d.id = v.document_id
LEFT JOIN gata_ingestion_step_log l ON l.run_id = r.id
GROUP BY r.id, d.id, d.project_id, d.original_filename, v.version_no, r.run_no, r.current_step,
         r.step_status, r.created, r.completed_at;

COMMENT ON VIEW gata_run_times IS
    'Wall-clock time of each run split into time in step attempts and time waiting: queued for a free worker slot, retry backoff, or a hold.';
COMMENT ON COLUMN gata_run_times.run_id IS
    'Run.';
COMMENT ON COLUMN gata_run_times.document_id IS
    'Document of the run.';
COMMENT ON COLUMN gata_run_times.project_id IS
    'Project of the document.';
COMMENT ON COLUMN gata_run_times.original_filename IS
    'File name as uploaded.';
COMMENT ON COLUMN gata_run_times.version_no IS
    'Document version the run processes.';
COMMENT ON COLUMN gata_run_times.run_no IS
    'Run number within the version.';
COMMENT ON COLUMN gata_run_times.current_step IS
    'Step the run is at.';
COMMENT ON COLUMN gata_run_times.step_status IS
    'Status of the current step: PENDING, RUNNING, DONE, or FAILED.';
COMMENT ON COLUMN gata_run_times.created IS
    'When the run was created.';
COMMENT ON COLUMN gata_run_times.completed_at IS
    'When the run reached step 100; NULL until then.';
COMMENT ON COLUMN gata_run_times.wall_clock IS
    'From creation to completion, or to now for a run not completed.';
COMMENT ON COLUMN gata_run_times.in_steps IS
    'Time spent in step attempts, failed ones included.';
COMMENT ON COLUMN gata_run_times.waiting IS
    'wall_clock minus in_steps: time no attempt was running. Large values point at worker concurrency limits, retry backoff, or a hold, not at slow steps.';
