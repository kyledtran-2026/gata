-- GATA schema 10/10: rows the application needs before it starts. Document types, the step
-- catalog, the step list of each document type, and the configuration groups.
--
-- Content types are the ones Apache Tika reports for each extension. With tika-core alone, an
-- Office file whose container it cannot open is reported as the generic OLE (x-tika-msoffice) or
-- OOXML (x-tika-ooxml) type; a ZIP-based OpenDocument or EPUB file without its mimetype entry first
-- as application/zip; Markdown as text/x-web-markdown; and text/plain covers a text, Markdown, CSV,
-- or TSV file Tika cannot tell from plain text.

-- ---------------------------------------------------------------------------
-- Document types
-- ---------------------------------------------------------------------------

INSERT INTO gata_doctypes (id, description, content_types) VALUES
    -- Parsed by MinerU (step 200)
    ('pdf',      'PDF document',                    '{application/pdf}'),
    ('doc',      'Word 97-2003 document',           '{application/msword,application/x-tika-msoffice}'),
    ('docx',     'Word document',
     '{application/vnd.openxmlformats-officedocument.wordprocessingml.document,application/x-tika-ooxml}'),
    ('ppt',      'PowerPoint 97-2003 presentation', '{application/vnd.ms-powerpoint,application/x-tika-msoffice}'),
    ('pptx',     'PowerPoint presentation',
     '{application/vnd.openxmlformats-officedocument.presentationml.presentation,application/x-tika-ooxml}'),
    ('rtf',      'Rich Text Format document',       '{application/rtf,text/rtf}'),
    ('odt',      'OpenDocument text',               '{application/vnd.oasis.opendocument.text,application/zip}'),
    ('odp',      'OpenDocument presentation',       '{application/vnd.oasis.opendocument.presentation,application/zip}'),
    ('epub',     'EPUB book',                       '{application/epub+zip,application/zip}'),
    ('html',     'HTML page',                       '{text/html,application/xhtml+xml}'),
    ('htm',      'HTML page',                       '{text/html,application/xhtml+xml}'),
    -- Uploaded images (described directly by step 300)
    ('png',      'PNG image',                       '{image/png}'),
    ('jpg',      'JPEG image',                      '{image/jpeg}'),
    ('jpeg',     'JPEG image',                      '{image/jpeg}'),
    -- Authored text and sheets (converted by step 210)
    ('md',       'Markdown document',               '{text/x-web-markdown,text/markdown,text/plain}'),
    ('markdown', 'Markdown document',               '{text/x-web-markdown,text/markdown,text/plain}'),
    ('txt',      'Plain-text document',             '{text/plain}'),
    ('csv',      'Comma-separated values',          '{text/csv,text/plain}'),
    ('tsv',      'Tab-separated values',            '{text/tab-separated-values,text/plain}'),
    ('xlsx',     'Excel workbook',
     '{application/vnd.openxmlformats-officedocument.spreadsheetml.sheet,application/x-tika-ooxml}'),
    ('xls',      'Excel 97-2003 workbook',          '{application/vnd.ms-excel,application/x-tika-msoffice}');

-- ---------------------------------------------------------------------------
-- Step catalog
-- ---------------------------------------------------------------------------

-- Defined by the code (net.peaxy.gata.intake.ingestion.step.Step): ids and codes must match the enum.
-- StepTest checks this list in the build, StepCatalogVerifier checks the database at startup.
-- The hundreds digit is the phase; ids leave gaps for steps between two others and for new phases.
INSERT INTO gata_ingestion_steps (id, code, description) VALUES
    -- 100 intake
    (100,  'upload',             'File stored in the object store and registered'),
    -- 200 parsing: one of the two, by document type
    (200,  'parse_mineru',       'Document parsed by MinerU 4 (PDF, image, Word, PowerPoint, OpenDocument, RTF, EPUB, HTML) and its output stored'),
    (210,  'parse_authored',     'Markdown, text, CSV, or spreadsheet converted to a content list'),
    -- 300 enrichment before chunking: what chunks are made from
    (300,  'describe_images',    'Images described by the vision model and stored in gata_images'),
    (310,  'reread_table_pages', 'Table pages without usable MinerU rows read again by the vision model'),
    (320,  'extract_tables',     'Tables classified, normalized, described by the chat model, and stored in gata_tables'),
    -- 400 chunking
    (400,  'chunk',              'Document split into retrieval chunks; an uploaded image becomes a FIGURE chunk of its description'),
    -- 500 and 600 enrichment after chunking
    (500,  'context_lines',      'Context lines: one model-written sentence per chunk placing it in its document, added to the chunk header'),
    (600,  'questions',          'Hypothetical questions written for each chunk by the chat model (HyPE)'),
    -- 700 indexing
    (700,  'embed',              'Chunks embedded into every ACTIVE or BUILDING embedding space after a canary check'),
    (1000, 'completed',          'Processing completed');

-- ---------------------------------------------------------------------------
-- Step lists
-- ---------------------------------------------------------------------------

-- Parsed documents: MinerU (200), image descriptions (300), table pages read again (310), tables
-- (320). Uploaded images skip MinerU: 300 describes the image and 400 makes it a FIGURE chunk; it
-- gets questions but no context line, since its description already says what it shows. Authored
-- files: 210 in place of MinerU, no images (300) and no page images (310); plain text has no tables
-- either (text laid out in columns is kept as preformatted text).
--
-- Optional steps enrich a document; the run completes without them, with gaps. Parsing, chunking,
-- and embedding are always required. Describing an uploaded image is required: the description is
-- its content.
INSERT INTO gata_map_ingestion_steps (ext, steps, optional_steps) VALUES
    ('pdf',      '{100,200,300,310,320,400,500,600,700,1000}', '{300,310,320,500,600}'),
    ('doc',      '{100,200,300,310,320,400,500,600,700,1000}', '{300,310,320,500,600}'),
    ('docx',     '{100,200,300,310,320,400,500,600,700,1000}', '{300,310,320,500,600}'),
    ('ppt',      '{100,200,300,310,320,400,500,600,700,1000}', '{300,310,320,500,600}'),
    ('pptx',     '{100,200,300,310,320,400,500,600,700,1000}', '{300,310,320,500,600}'),
    ('rtf',      '{100,200,300,310,320,400,500,600,700,1000}', '{300,310,320,500,600}'),
    ('odt',      '{100,200,300,310,320,400,500,600,700,1000}', '{300,310,320,500,600}'),
    ('odp',      '{100,200,300,310,320,400,500,600,700,1000}', '{300,310,320,500,600}'),
    ('epub',     '{100,200,300,310,320,400,500,600,700,1000}', '{300,310,320,500,600}'),
    ('html',     '{100,200,300,310,320,400,500,600,700,1000}', '{300,310,320,500,600}'),
    ('htm',      '{100,200,300,310,320,400,500,600,700,1000}', '{300,310,320,500,600}'),
    ('png',      '{100,300,400,600,700,1000}',                 '{600}'),
    ('jpg',      '{100,300,400,600,700,1000}',                 '{600}'),
    ('jpeg',     '{100,300,400,600,700,1000}',                 '{600}'),
    ('md',       '{100,210,320,400,500,600,700,1000}',         '{320,500,600}'),
    ('markdown', '{100,210,320,400,500,600,700,1000}',         '{320,500,600}'),
    ('txt',      '{100,210,400,500,600,700,1000}',             '{500,600}'),
    ('csv',      '{100,210,320,400,500,600,700,1000}',         '{320,500,600}'),
    ('tsv',      '{100,210,320,400,500,600,700,1000}',         '{320,500,600}'),
    ('xlsx',     '{100,210,320,400,500,600,700,1000}',         '{320,500,600}'),
    ('xls',      '{100,210,320,400,500,600,700,1000}',         '{320,500,600}');

-- ---------------------------------------------------------------------------
-- Configuration groups
-- ---------------------------------------------------------------------------

INSERT INTO gata_app_config_type (id, description) VALUES
    ('APP', 'Application settings');
