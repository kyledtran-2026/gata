-- GATA schema change 14: how well a run's extraction profile fits its document
-- (claude/extraction-learning-plan.md, stage 9). Step 400 measures the structure it chunked and
-- records the measures on the run, so a project's fit can be reported from its completed runs
-- without building any document again, and a drop in fit can suggest a learning session.
--
-- No coded values: both columns are numbers.
--
-- Written to run twice: columns are added if missing, constraints are dropped if they exist and
-- added again, and comments are set again.

ALTER TABLE gata_ingestion_runs ADD COLUMN IF NOT EXISTS extraction_score DOUBLE PRECISION;
ALTER TABLE gata_ingestion_runs ADD COLUMN IF NOT EXISTS extraction_agreement DOUBLE PRECISION;

ALTER TABLE gata_ingestion_runs DROP CONSTRAINT IF EXISTS gata_ingestion_runs_extraction_fit_ck;
ALTER TABLE gata_ingestion_runs ADD CONSTRAINT gata_ingestion_runs_extraction_fit_ck
    CHECK ((extraction_score IS NULL OR extraction_score BETWEEN 0 AND 1)
           AND (extraction_agreement IS NULL OR extraction_agreement BETWEEN 0 AND 1));

COMMENT ON COLUMN gata_ingestion_runs.extraction_score IS
    'ProfileScore of the structure step 400 chunked, built with the run''s extraction profile: 0 to 1, higher when the text sits in numbered sections of moderate size whose numbers count up. Written by every step 400 attempt; NULL before step 400 ran, and for an uploaded image, which has no structure.';
COMMENT ON COLUMN gata_ingestion_runs.extraction_agreement IS
    'OutlineAgreement of the same structure with the document''s own page labels and contents: 0 to 1. NULL when the document has neither to measure against, or step 400 has not run.';
