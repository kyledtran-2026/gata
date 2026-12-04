-- GATA Phase 1 seed data: document types, step catalog, step lists per document type.
-- Idempotent: can be run again without errors or duplicates.

-- Document types. Existing rows are left alone, so content types edited later are kept.
INSERT INTO gata_doctypes (id, description, content_types) VALUES
                                                               ('pdf',  'PDF document',          '{application/pdf}'),
                                                               ('doc',  'Word 97-2003 document', '{application/msword,application/x-tika-msoffice}'),
                                                               ('docx', 'Word document',         '{application/vnd.openxmlformats-officedocument.wordprocessingml.document,application/x-tika-ooxml}'),
                                                               ('png',  'PNG image',             '{image/png}'),
                                                               ('jpg',  'JPEG image',            '{image/jpeg}'),
                                                               ('jpeg', 'JPEG image',            '{image/jpeg}')
    ON CONFLICT (id) DO NOTHING;

-- Step catalog. Defined by the code, so existing rows are updated to match.
-- Numbered by tens to leave room for new steps.
INSERT INTO gata_ingestion_steps (id, code, description) VALUES
                                                             (10,  'upload',           'File stored in the object store and registered'),
                                                             (15,  'convert',          'Office document converted to PDF'),
                                                             (20,  'data_parsing',     'Document parsed by MinerU and artifacts stored'),
                                                             (30,  'data_extraction',  'MinerU output split into retrieval chunks'),
                                                             (40,  'table_extraction', 'Large tables extracted into structured form'),
                                                             (50,  'data_enrichment',  'Image descriptions and document, chapter, and section summaries'),
                                                             (60,  'q_and_a',          'Hypothetical questions generated (HyPE)'),
                                                             (70,  'data_embedding',   'Embeddings and full-text search vectors created'),
                                                             (100, 'completed',        'Processing completed')
    ON CONFLICT (id) DO UPDATE
                            SET code        = EXCLUDED.code,
                            description = EXCLUDED.description;

-- Step lists. Existing rows are left alone, so lists changed through the API are kept.
-- Remove step 15 from doc/docx if the deployed MinerU version reads Office files directly.
INSERT INTO gata_map_ingestion_steps (ext, steps) VALUES
                                                      ('pdf',  '{10,20,30,40,50,60,70,100}'),
                                                      ('doc',  '{10,15,20,30,40,50,60,70,100}'),
                                                      ('docx', '{10,15,20,30,40,50,60,70,100}'),
                                                      ('png',  '{10,50,60,70,100}'),
                                                      ('jpg',  '{10,50,60,70,100}'),
                                                      ('jpeg', '{10,50,60,70,100}')
    ON CONFLICT (ext) DO NOTHING;