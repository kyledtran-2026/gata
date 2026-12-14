-- The section tree of each run, so a retrieval application can expand a chunk to its section,
-- its subsections, or its parent, and cite the heading. Written by step 30 with the chunks.

CREATE TABLE IF NOT EXISTS gata_sections (
    ingestion_run_id   UUID NOT NULL
                       REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    section_no         INTEGER NOT NULL,
    parent_no          INTEGER,
    kind               VARCHAR(12) NOT NULL,
    number             TEXT,
    title              TEXT NOT NULL,
    heading            TEXT NOT NULL,
    section_path       TEXT NOT NULL,
    depth              INTEGER NOT NULL,
    synthetic          BOOLEAN NOT NULL,
    chunks             INTEGER NOT NULL,
    first_ordinal      INTEGER,
    last_ordinal       INTEGER,
    subtree_first_ordinal INTEGER,
    subtree_last_ordinal  INTEGER,
    first_page_idx     INTEGER,
    last_page_idx      INTEGER,
    CONSTRAINT gata_sections_pk PRIMARY KEY (ingestion_run_id, section_no),
    CONSTRAINT gata_sections_parent_fk FOREIGN KEY (ingestion_run_id, parent_no)
        REFERENCES gata_sections (ingestion_run_id, section_no) ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT gata_sections_root_ck CHECK ((section_no = 0) = (parent_no IS NULL)),
    CONSTRAINT gata_sections_order_ck CHECK (parent_no IS NULL OR parent_no < section_no),
    CONSTRAINT gata_sections_kind_ck
        CHECK (kind IN ('ROOT', 'CHAPTER', 'APPENDIX', 'SECTION', 'NUMBERED', 'TITLED', 'NAVIGATION')),
    CONSTRAINT gata_sections_chunks_ck CHECK (
        chunks >= 0
        AND (chunks = 0) = (first_ordinal IS NULL)
        AND (first_ordinal IS NULL) = (last_ordinal IS NULL)
        AND (first_ordinal IS NULL OR first_ordinal <= last_ordinal)),
    CONSTRAINT gata_sections_subtree_ck CHECK (
        (subtree_first_ordinal IS NULL) = (subtree_last_ordinal IS NULL)
        AND (subtree_first_ordinal IS NULL OR subtree_first_ordinal <= subtree_last_ordinal)
        AND (first_ordinal IS NULL OR (subtree_first_ordinal <= first_ordinal AND last_ordinal <= subtree_last_ordinal))),
    CONSTRAINT gata_sections_pages_ck CHECK (
        (first_page_idx IS NULL) = (last_page_idx IS NULL)
        AND (first_page_idx IS NULL OR first_page_idx <= last_page_idx))
);

COMMENT ON TABLE gata_sections IS
    'Sections of a run''s structured document, one row per StructuredDocument.sections() entry, numbered as gata_chunks.section_no. Rewritten by every attempt of step 30. A section''s subtree (itself and its descendants) is one run of chunk ordinals, subtree_first_ordinal to subtree_last_ordinal.';
COMMENT ON COLUMN gata_sections.ingestion_run_id IS
    'Run the section belongs to; its chunks have the same run.';
COMMENT ON COLUMN gata_sections.section_no IS
    'Position in the depth-first section list, root 0; gata_chunks.section_no points here.';
COMMENT ON COLUMN gata_sections.parent_no IS
    'Enclosing section; NULL for the root. Always lower than section_no.';
COMMENT ON COLUMN gata_sections.kind IS
    'What opened the section: ROOT, CHAPTER, APPENDIX, SECTION, NUMBERED, TITLED, NAVIGATION (contents pages).';
COMMENT ON COLUMN gata_sections.number IS
    'The printed number ("6-4.3", "K", "II"); NULL for unnumbered sections.';
COMMENT ON COLUMN gata_sections.title IS
    'Heading text without the number; chapter and appendix titles include their label.';
COMMENT ON COLUMN gata_sections.heading IS
    'The heading as a reader quotes it ("6-4.3 Platform Maintenance Extension"); empty for the root.';
COMMENT ON COLUMN gata_sections.section_path IS
    'Breadcrumb of headings from the top, as gata_chunks.section_path; empty for the root.';
COMMENT ON COLUMN gata_sections.depth IS
    '0 for the root, 1 for chapters and appendices, deeper below.';
COMMENT ON COLUMN gata_sections.synthetic IS
    'Opened from a change of page label because the heading itself was not in the text.';
COMMENT ON COLUMN gata_sections.chunks IS
    'Chunks with this section_no. 0 for a section without content of its own, and for a small leaf joined with its siblings, whose text is in the parent''s chunks under its own heading.';
COMMENT ON COLUMN gata_sections.first_ordinal IS
    'First chunk with this section_no; NULL when chunks is 0.';
COMMENT ON COLUMN gata_sections.last_ordinal IS
    'Last chunk with this section_no; NULL when chunks is 0.';
COMMENT ON COLUMN gata_sections.subtree_first_ordinal IS
    'First chunk of the section and its descendants; NULL when none of them has chunks.';
COMMENT ON COLUMN gata_sections.subtree_last_ordinal IS
    'Last chunk of the section and its descendants; NULL when none of them has chunks.';
COMMENT ON COLUMN gata_sections.first_page_idx IS
    '0-based first page of the content of the section and its descendants; NULL without content.';
COMMENT ON COLUMN gata_sections.last_page_idx IS
    '0-based last page of the content of the section and its descendants; NULL without content.';
