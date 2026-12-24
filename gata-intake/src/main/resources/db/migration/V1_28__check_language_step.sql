-- GATA schema change 28: step check_language (215), between parsing and image descriptions.
--
-- A document with nothing in its project's language (a French manual in an English project) is in the
-- wrong project. Step 215 fails it before a model works on it. The step is required, so it is in no
-- type's optional_steps: the model steps after it are optional, and a failure in one of those is
-- only recorded as skipped.
--
-- Every type with a parsing step gets it. Uploaded images do not: they have no text before step 300
-- describes them. Its id is above 210 (parse_authored), so it follows whichever parsing step the type
-- has, and a run held at the last parsing step (learning sessions hold there) is checked on release.
--
-- Runs keep the step list they were created with; a refresh copies the type's current list. The
-- statements set fixed values, so the migration can run twice.

INSERT INTO gata_ingestion_steps (id, code, description) VALUES
    (215, 'check_language', 'Document checked for text in the project''s language, before any model step works on it')
ON CONFLICT (id) DO UPDATE SET code = EXCLUDED.code, description = EXCLUDED.description;

UPDATE gata_map_ingestion_steps
SET steps = '{100,200,205,215,300,310,320,400,500,600,700,1000}'
WHERE ext IN ('pdf');

UPDATE gata_map_ingestion_steps
SET steps = '{100,200,215,300,310,320,400,500,600,700,1000}'
WHERE ext IN ('doc', 'docx', 'ppt', 'pptx', 'rtf', 'odt', 'odp', 'epub', 'html', 'htm');

UPDATE gata_map_ingestion_steps
SET steps = '{100,210,215,320,400,500,600,700,1000}'
WHERE ext IN ('md', 'markdown', 'csv', 'tsv', 'xlsx', 'xls');

UPDATE gata_map_ingestion_steps
SET steps = '{100,210,215,400,500,600,700,1000}'
WHERE ext IN ('txt');
