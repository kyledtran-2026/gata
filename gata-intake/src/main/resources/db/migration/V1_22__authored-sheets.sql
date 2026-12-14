-- GATA authored sheets: CSV, TSV, and Excel uploads, converted by step 21 (one table per sheet,
-- header checked) instead of parsed by MinerU. Idempotent: can be run again without errors or
-- duplicates. Step 21 itself is in the catalog since V1_21.

-- ---------------------------------------------------------------------------
-- Document types
-- ---------------------------------------------------------------------------

-- The content types Tika reports for these names. With tika-core alone, an Office file whose
-- container it cannot open is reported as the generic OOXML or OLE type, as for docx and doc;
-- text/plain covers a CSV or TSV Tika cannot tell from plain text. Existing rows are left alone,
-- so content types edited later are kept.
INSERT INTO gata_doctypes (id, description, content_types) VALUES
    ('csv',  'Comma-separated values', '{text/csv,text/plain}'),
    ('tsv',  'Tab-separated values',   '{text/tab-separated-values,text/plain}'),
    ('xlsx', 'Excel workbook',         '{application/vnd.openxmlformats-officedocument.spreadsheetml.sheet,application/x-tika-ooxml}'),
    ('xls',  'Excel 97-2003 workbook', '{application/vnd.ms-excel,application/x-tika-msoffice}')
ON CONFLICT (id) DO NOTHING;

-- ---------------------------------------------------------------------------
-- Step lists
-- ---------------------------------------------------------------------------

-- Step 21 writes each sheet's table; 27 stores, normalizes (with the checked header as its one
-- header row), and describes it. No 25 (no images) and no 26 (no page images). Existing rows are
-- left alone, so lists changed through the API are kept.
INSERT INTO gata_map_ingestion_steps (ext, steps) VALUES
    ('csv',  '{10,21,27,30,50,60,70,100}'),
    ('tsv',  '{10,21,27,30,50,60,70,100}'),
    ('xlsx', '{10,21,27,30,50,60,70,100}'),
    ('xls',  '{10,21,27,30,50,60,70,100}')
ON CONFLICT (ext) DO NOTHING;
