-- GATA authored text documents: Markdown and plain-text uploads, converted by step 21 instead of
-- parsed by MinerU. Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- Step catalog
-- ---------------------------------------------------------------------------

-- Step 21 takes the place of MinerU (20) for files that carry their own structure. It writes a
-- content list in MinerU's format under the run's text/ prefix, so every later step reads it as it
-- reads MinerU's. Defined by the code, so an existing row is updated to match.
INSERT INTO gata_ingestion_steps (id, code, description) VALUES
    (21, 'authored_parsing', 'Markdown, text, CSV, or spreadsheet converted to a content list')
ON CONFLICT (id) DO UPDATE
    SET code        = EXCLUDED.code,
        description = EXCLUDED.description;

-- ---------------------------------------------------------------------------
-- Document types
-- ---------------------------------------------------------------------------

-- Tika reports text/x-web-markdown for a .md or .markdown name; text/markdown is the registered
-- type, and text/plain covers a file Tika cannot tell from plain text. Existing rows are left
-- alone, so content types edited later are kept.
INSERT INTO gata_doctypes (id, description, content_types) VALUES
    ('md',       'Markdown document',   '{text/x-web-markdown,text/markdown,text/plain}'),
    ('markdown', 'Markdown document',   '{text/x-web-markdown,text/markdown,text/plain}'),
    ('txt',      'Plain-text document', '{text/plain}')
ON CONFLICT (id) DO NOTHING;

-- ---------------------------------------------------------------------------
-- Step lists
-- ---------------------------------------------------------------------------

-- No 25 (no images) and no 26 (no page images to read again). Markdown keeps 27 for its tables;
-- plain text has none (text laid out in columns is kept as preformatted text). Existing rows are
-- left alone, so lists changed through the API are kept.
INSERT INTO gata_map_ingestion_steps (ext, steps) VALUES
    ('md',       '{10,21,27,30,50,60,70,100}'),
    ('markdown', '{10,21,27,30,50,60,70,100}'),
    ('txt',      '{10,21,30,50,60,70,100}')
ON CONFLICT (ext) DO NOTHING;
