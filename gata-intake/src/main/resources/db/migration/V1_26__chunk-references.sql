-- What chunk text points to: sections, tables, and figures of its own document, and other
-- documents by their printed id. Written by step 30 with the chunks; see ReferenceFinder.

ALTER TABLE gata_ingestion_runs ADD COLUMN IF NOT EXISTS printed_document_id TEXT;

COMMENT ON COLUMN gata_ingestion_runs.printed_document_id IS
    'The identifier printed in the page header on most pages of the run''s document ("SG818-SZ-MMM-030"), as step 30 read it; NULL when there is none. References from other documents resolve to the document whose active run prints it.';

CREATE TABLE IF NOT EXISTS gata_chunk_references (
    chunk_id             UUID NOT NULL
                         REFERENCES gata_chunks (id) ON DELETE CASCADE,
    kind                 VARCHAR(10) NOT NULL,
    label                TEXT NOT NULL,
    target_section_no    INTEGER,
    target_element_index INTEGER,
    CONSTRAINT gata_chunk_references_pk PRIMARY KEY (chunk_id, kind, label),
    CONSTRAINT gata_chunk_references_kind_ck CHECK (kind IN ('SECTION', 'TABLE', 'FIGURE', 'DOCUMENT')),
    CONSTRAINT gata_chunk_references_label_ck CHECK (btrim(label) <> ''),
    CONSTRAINT gata_chunk_references_section_ck CHECK (kind <> 'DOCUMENT' OR target_section_no IS NULL),
    CONSTRAINT gata_chunk_references_element_ck
        CHECK (target_element_index IS NULL OR (kind IN ('TABLE', 'FIGURE') AND target_section_no IS NOT NULL))
);

-- Incoming references: which chunks name a document, table, or section.
CREATE INDEX IF NOT EXISTS gata_chunk_references_label_ix
    ON gata_chunk_references (kind, upper(label));

COMMENT ON TABLE gata_chunk_references IS
    'References in a chunk''s text ("paragraph 6-4.2", "Table 7-8", "Figure FO-45, Sheet 3", "SG818-SZ-MMM-040"), each once per chunk. Sections, tables, and figures resolve within the chunk''s document when step 30 writes them; documents resolve at read time in gata_chunk_reference_targets. Deleted with the chunk.';
COMMENT ON COLUMN gata_chunk_references.chunk_id IS
    'Chunk whose text holds the reference.';
COMMENT ON COLUMN gata_chunk_references.kind IS
    'SECTION (a section number), TABLE, FIGURE (by caption label), or DOCUMENT (an identifier shaped like the document''s own printed id).';
COMMENT ON COLUMN gata_chunk_references.label IS
    'As stored for lookup: "6-4.2", "Table 7-8", "Figure 6-2 Sheet 3", "SG818-SZ-MMM-040".';
COMMENT ON COLUMN gata_chunk_references.target_section_no IS
    'Section of the chunk''s own document the reference resolves to (gata_chunks.section_no of the same run). NULL when unresolved, for example a paragraph of another volume, and always for DOCUMENT.';
COMMENT ON COLUMN gata_chunk_references.target_element_index IS
    'First MinerU element of the referenced table or figure, for its chunks (gata_chunks.element_indexes, gata_tables). NULL for sections and documents.';

-- Targets as of now: a DOCUMENT reference resolves to the one other document of the project whose
-- active run prints that id, so a volume ingested later is found without re-chunking. Two documents
-- printing the same id leave it unresolved.
CREATE OR REPLACE VIEW gata_chunk_reference_targets AS
SELECT r.chunk_id,
       c.project_id,
       c.document_id,
       c.ingestion_run_id,
       r.kind,
       r.label,
       CASE
           WHEN r.kind = 'DOCUMENT' THEN CASE WHEN t.matches = 1 THEN t.document_id END
           WHEN r.target_section_no IS NOT NULL THEN c.document_id
       END AS target_document_id,
       r.target_section_no,
       r.target_element_index
FROM gata_chunk_references r
JOIN gata_chunks c ON c.id = r.chunk_id
LEFT JOIN LATERAL (
    SELECT (array_agg(d.id ORDER BY d.id))[1] AS document_id, count(*) AS matches
    FROM gata_documents d
    JOIN gata_ingestion_runs ir ON ir.id = d.active_run_id
    WHERE r.kind = 'DOCUMENT'
      AND d.project_id = c.project_id
      AND d.id <> c.document_id
      AND upper(ir.printed_document_id) = upper(r.label)
) t ON true;

COMMENT ON VIEW gata_chunk_reference_targets IS
    'gata_chunk_references with the document each resolves to now: the chunk''s own document for a resolved SECTION, TABLE, or FIGURE; for DOCUMENT, the one other document of the project whose active run prints the label as its id. target_document_id is NULL when unresolved or ambiguous.';
