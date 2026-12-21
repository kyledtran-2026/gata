-- GATA schema change 15: an index on the active chunks of a project.
--
-- gata_chunks had no index leading with project_id: keyword search reaches a project's chunks
-- through its GIN indexes, and everything else reads a run (gata_chunks_ordinal_uk). Reading a
-- project's active chunks by themselves (the question sample, the question preview sample)
-- scanned every chunk of every project. The index is partial on active, like the search indexes,
-- because nothing reads a project's inactive chunks by project.
--
-- kind is the second column so a sample limited to some kinds reads only those. IF NOT EXISTS
-- lets the migration run twice.

CREATE INDEX IF NOT EXISTS gata_chunks_project_active_ix
    ON gata_chunks (project_id, kind)
    WHERE active;

COMMENT ON INDEX gata_chunks_project_active_ix IS
    'Active chunks of a project, by kind: the question sample (GET /projects/{id}/questions/sample) and the question preview sample read a project''s chunks without a run.';
