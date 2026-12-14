-- GATA: tables with a fused header, and drawing tables linked to their figure by label.
-- Comments only; idempotent: can be run again without errors.

COMMENT ON COLUMN gata_tables.issues IS
    'Repairs and problems found while normalizing, as a JSON array of objects with a "type": ColumnMismatch (a page with another column count), SplitRowJoined, GroupValueCarried, or CollapsedHeader (a header cell over 120 characters: MinerU fused the headings into one cell).';
COMMENT ON COLUMN gata_tables.reliable IS
    'False when a page''s column count differs from the first page''s or the header is collapsed (see issues); such tables are candidates for re-extraction.';
COMMENT ON COLUMN gata_tables.skip_reason IS
    'Why the table is not described: NOT_A_DATA_TABLE (DRAWING, LAYOUT, or IMAGE_TABLE), INCOMPLETE (REAL_INCOMPLETE, described after re-extraction), NO_ROWS, or HEADER_COLLAPSED (MinerU fused the header into one cell; described after re-extraction).';
COMMENT ON COLUMN gata_tables.figure_element_index IS
    'Element index of the drawing a DRAWING table belongs to: the largest drawing on the table''s page, or else the image with the same figure label and sheet at most 3 pages away. NULL when there is none.';
