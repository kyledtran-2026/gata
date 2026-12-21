-- GATA schema change 19: step reread_text (205), between MinerU's parsing and image descriptions.
--
-- Some PDFs place glyphs one at a time, and MinerU's reading of them breaks words apart
-- ("e ng i n e sta rti ng"). Step 205 reads each text block again from the PDF's text layer with
-- PDFBox and, where the letters are the same and the word breaks better, stores the replacement
-- under the run's textlayer/ prefix; later steps load the content list with it applied.
--
-- Only PDFs get the step: the other MinerU types are read natively, without a text layer to read
-- again. It is optional: when it cannot read the PDF, the run goes on with MinerU's text. Its id is
-- below 210 (parse_authored), so a run held at the last parsing step (learning sessions hold there)
-- has its text read again before anyone previews it.
--
-- Runs keep the step list they were created with; a refresh copies the type's current list, so a
-- refreshed PDF run gets step 205. The statements set fixed values, so the migration can run twice.

INSERT INTO gata_ingestion_steps (id, code, description) VALUES
    (205, 'reread_text', 'Text of MinerU''s blocks read again from the PDF''s text layer where the letters match and the word breaks are better')
ON CONFLICT (id) DO UPDATE SET code = EXCLUDED.code, description = EXCLUDED.description;

UPDATE gata_map_ingestion_steps
SET steps          = '{100,200,205,300,310,320,400,500,600,700,1000}',
    optional_steps = '{205,300,310,320,500,600}'
WHERE ext = 'pdf';
