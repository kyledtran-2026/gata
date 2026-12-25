-- GATA schema change 30: what a document is about, as a person names it.
--
-- Step 400 puts a document line in front of every chunk of a document, so a chunk found alone still
-- says what it is from. The printed title often does not say which equipment the document covers
-- ("OPERATOR'S MANUAL" on five different trucks), and the file name does not always either. The
-- subject is the reviewer's own words for it, and leads the document line.
--
-- Written to run twice: the column is added if missing, the constraint is dropped if it exists and
-- added again, and the comment is set again.

ALTER TABLE gata_documents ADD COLUMN IF NOT EXISTS subject VARCHAR(200);

ALTER TABLE gata_documents DROP CONSTRAINT IF EXISTS gata_documents_subject_ck;
ALTER TABLE gata_documents ADD CONSTRAINT gata_documents_subject_ck
    CHECK (btrim(subject) <> '');

COMMENT ON COLUMN gata_documents.subject IS
    'What the document covers, for example Peterbilt Model 520: the first words of the header of every chunk, before the printed id and title. Set through PUT /documents/{documentId}/subject; applied the next time step 400 runs for the document. NULL: a document without a printed id is named by its file name in words.';
