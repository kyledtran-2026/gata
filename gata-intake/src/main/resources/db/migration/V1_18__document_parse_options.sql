-- GATA schema change 18: MinerU parse options per document, and the options each run was parsed with.
--
-- gata.mineru.parse-options applies to every document. Some PDFs carry a text layer whose glyphs
-- are placed one by one, so MinerU's reading of it puts spaces inside words ("e ng i n e"); OCR of
-- the rendered page reads the same page cleanly. The document columns let one document be parsed
-- with another OCR mode or tier without changing the rest. NULL in a column means the configured
-- value applies.
--
-- The run columns record what step 200 sent to MinerU, so two runs of one document can be compared
-- knowing how each was parsed. parse_ocr_mode is set whenever a task is submitted; parse_tier stays
-- NULL when no tier was requested and the server chose its own.
--
-- Codes are the constant names of MineruProperties.OcrMode (catalog parseOcrMode) and
-- MineruProperties.Tier (catalog parseTier). Columns are added with IF NOT EXISTS and constraints
-- dropped and added again, so the migration can run twice.

-- ---------------------------------------------------------------------------
-- Documents: the override
-- ---------------------------------------------------------------------------

ALTER TABLE gata_documents ADD COLUMN IF NOT EXISTS parse_ocr_mode VARCHAR(10);
ALTER TABLE gata_documents ADD COLUMN IF NOT EXISTS parse_tier VARCHAR(10);

ALTER TABLE gata_documents DROP CONSTRAINT IF EXISTS gata_documents_parse_ocr_mode_ck;
ALTER TABLE gata_documents ADD CONSTRAINT gata_documents_parse_ocr_mode_ck
    CHECK (parse_ocr_mode IN ('AUTO', 'TXT', 'OCR'));

ALTER TABLE gata_documents DROP CONSTRAINT IF EXISTS gata_documents_parse_tier_ck;
ALTER TABLE gata_documents ADD CONSTRAINT gata_documents_parse_tier_ck
    CHECK (parse_tier IN ('FLASH', 'BASIC', 'STANDARD', 'ADVANCED'));

COMMENT ON COLUMN gata_documents.parse_ocr_mode IS
    'MinerU ocr_mode for this document''s next parse, overriding gata.mineru.parse-options.ocr-mode: AUTO (MinerU chooses per page), TXT (the PDF''s text layer only), OCR (recognize the rendered pages, ignoring the text layer). NULL: the configured mode. Set with PUT /api/v1/documents/{id}/parse-options; a new run or a refresh from step 200 applies it.';
COMMENT ON COLUMN gata_documents.parse_tier IS
    'MinerU tier for this document''s next parse, overriding gata.mineru.parse-options.tier: FLASH, BASIC, STANDARD, ADVANCED. NULL: the configured tier, or the server''s choice when none is configured. Office, OpenDocument, EPUB and HTML files are parsed at the flash tier whatever is requested.';

-- ---------------------------------------------------------------------------
-- Runs: what was sent
-- ---------------------------------------------------------------------------

ALTER TABLE gata_ingestion_runs ADD COLUMN IF NOT EXISTS parse_ocr_mode VARCHAR(10);
ALTER TABLE gata_ingestion_runs ADD COLUMN IF NOT EXISTS parse_tier VARCHAR(10);

ALTER TABLE gata_ingestion_runs DROP CONSTRAINT IF EXISTS gata_ingestion_runs_parse_ocr_mode_ck;
ALTER TABLE gata_ingestion_runs ADD CONSTRAINT gata_ingestion_runs_parse_ocr_mode_ck
    CHECK (parse_ocr_mode IN ('AUTO', 'TXT', 'OCR'));

ALTER TABLE gata_ingestion_runs DROP CONSTRAINT IF EXISTS gata_ingestion_runs_parse_tier_ck;
ALTER TABLE gata_ingestion_runs ADD CONSTRAINT gata_ingestion_runs_parse_tier_ck
    CHECK (parse_tier IN ('FLASH', 'BASIC', 'STANDARD', 'ADVANCED'));

-- A requested tier is only ever written together with the OCR mode of the same submission.
ALTER TABLE gata_ingestion_runs DROP CONSTRAINT IF EXISTS gata_ingestion_runs_parse_options_ck;
ALTER TABLE gata_ingestion_runs ADD CONSTRAINT gata_ingestion_runs_parse_options_ck
    CHECK (parse_tier IS NULL OR parse_ocr_mode IS NOT NULL);

COMMENT ON COLUMN gata_ingestion_runs.parse_ocr_mode IS
    'ocr_mode step 200 sent to MinerU with the run''s last submission: the document''s parse_ocr_mode, else gata.mineru.parse-options.ocr-mode. NULL when no submission was recorded (a run without step 200).';
COMMENT ON COLUMN gata_ingestion_runs.parse_tier IS
    'Tier step 200 requested with the run''s last submission: the document''s parse_tier, else gata.mineru.parse-options.tier. NULL with parse_ocr_mode set: no tier was requested and the server chose. The tier that actually parsed the file is in step 200''s details (tier).';
