-- GATA on MinerU 4: Office, OpenDocument, RTF, EPUB and HTML files are parsed natively by step 20,
-- so step 15 (Office-to-PDF conversion) is removed. Markdown, text, CSV, TSV and Excel stay on
-- step 21, whose header rule MinerU does not apply.
-- Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- Document types
-- ---------------------------------------------------------------------------

-- The content types Tika reports. With tika-core alone, an Office file whose container it cannot
-- open is reported as the generic OLE or OOXML type, and a ZIP-based OpenDocument or EPUB file
-- without its mimetype entry first as application/zip. Existing rows are left alone, so content
-- types edited later are kept.
INSERT INTO gata_doctypes (id, description, content_types) VALUES
    ('ppt',  'PowerPoint 97-2003 presentation', '{application/vnd.ms-powerpoint,application/x-tika-msoffice}'),
    ('pptx', 'PowerPoint presentation',
     '{application/vnd.openxmlformats-officedocument.presentationml.presentation,application/x-tika-ooxml}'),
    ('rtf',  'Rich Text Format document',       '{application/rtf,text/rtf}'),
    ('odt',  'OpenDocument text',               '{application/vnd.oasis.opendocument.text,application/zip}'),
    ('odp',  'OpenDocument presentation',       '{application/vnd.oasis.opendocument.presentation,application/zip}'),
    ('epub', 'EPUB book',                       '{application/epub+zip,application/zip}'),
    ('html', 'HTML page',                       '{text/html,application/xhtml+xml}'),
    ('htm',  'HTML page',                       '{text/html,application/xhtml+xml}')
ON CONFLICT (id) DO NOTHING;

-- ---------------------------------------------------------------------------
-- Step lists
-- ---------------------------------------------------------------------------

-- Word: MinerU reads the file itself. Existing runs keep the list they copied; see below.
UPDATE gata_map_ingestion_steps
SET steps = array_remove(steps, 15)
WHERE 15 = ANY (steps);

-- New types get the PDF path: 25 describes the pictures MinerU extracts, 26 reads a picture of a
-- table again from MinerU's crop, 27 stores tables. Existing rows are left alone, so lists changed
-- through the API are kept.
INSERT INTO gata_map_ingestion_steps (ext, steps) VALUES
    ('ppt',  '{10,20,25,26,27,30,50,60,70,100}'),
    ('pptx', '{10,20,25,26,27,30,50,60,70,100}'),
    ('rtf',  '{10,20,25,26,27,30,50,60,70,100}'),
    ('odt',  '{10,20,25,26,27,30,50,60,70,100}'),
    ('odp',  '{10,20,25,26,27,30,50,60,70,100}'),
    ('epub', '{10,20,25,26,27,30,50,60,70,100}'),
    ('html', '{10,20,25,26,27,30,50,60,70,100}'),
    ('htm',  '{10,20,25,26,27,30,50,60,70,100}')
ON CONFLICT (ext) DO NOTHING;

-- ---------------------------------------------------------------------------
-- Step catalog
-- ---------------------------------------------------------------------------

DO $do$
BEGIN
    -- Runs not standing on step 15 drop it from their copied list. A run on it (a .doc or .docx
    -- that failed there) keeps it, and is refreshed or uploaded again after the upgrade.
    UPDATE gata_ingestion_runs
    SET steps = array_remove(steps, 15)
    WHERE 15 = ANY (steps) AND current_step <> 15;

    IF NOT EXISTS (SELECT 1 FROM gata_ingestion_runs WHERE current_step = 15 OR hold_after_step = 15 OR 15 = ANY (steps))
       AND NOT EXISTS (SELECT 1 FROM gata_project_ingestion_settings WHERE hold_after_step = 15) THEN
        DELETE FROM gata_ingestion_steps WHERE id = 15;
    ELSE
        UPDATE gata_ingestion_steps
        SET description = 'Removed; MinerU 4 parses Office files natively in step 20'
        WHERE id = 15;
    END IF;
END;
$do$;

INSERT INTO gata_ingestion_steps (id, code, description) VALUES
    (20, 'data_parsing',
     'Document parsed by MinerU 4 (PDF, image, Word, PowerPoint, OpenDocument, RTF, EPUB, HTML); output and content lists stored')
ON CONFLICT (id) DO UPDATE
    SET code        = EXCLUDED.code,
        description = EXCLUDED.description;
