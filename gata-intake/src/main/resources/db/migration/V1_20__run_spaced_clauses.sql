-- Letter-spaced clauses step 400 repaired, found ambiguous, or could not read (LetterSpacingRepair).
-- Idempotent: runs again without error.

CREATE TABLE IF NOT EXISTS gata_run_spaced_clauses (
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    clause_no        INTEGER NOT NULL,
    element_index    INTEGER,
    outcome          VARCHAR(12) NOT NULL,
    original         TEXT NOT NULL,
    repaired         TEXT NOT NULL,
    spans            TEXT[] NOT NULL DEFAULT '{}',
    fragments        TEXT[] NOT NULL DEFAULT '{}',
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_run_spaced_clauses_pk PRIMARY KEY (ingestion_run_id, clause_no),
    CONSTRAINT gata_run_spaced_clauses_outcome_ck CHECK (outcome IN ('REPAIRED', 'AMBIGUOUS', 'UNRESOLVED')),
    CONSTRAINT gata_run_spaced_clauses_spans_ck CHECK ((outcome = 'REPAIRED') = (cardinality(spans) = 0)),
    CONSTRAINT gata_run_spaced_clauses_fragments_ck CHECK ((outcome = 'UNRESOLVED') = (cardinality(fragments) > 0)),
    CONSTRAINT gata_run_spaced_clauses_no_ck CHECK (clause_no > 0),
    CONSTRAINT gata_run_spaced_clauses_element_ck CHECK (element_index IS NULL OR element_index >= 0)
);

-- A run's clauses by outcome (review of one document).
CREATE INDEX IF NOT EXISTS gata_run_spaced_clauses_outcome_ix
    ON gata_run_spaced_clauses (ingestion_run_id, outcome);

COMMENT ON TABLE gata_run_spaced_clauses IS
    'Clauses of letter-spaced text in a run''s document ("I n cold weathe r,") and what step 400 did with each: REPAIRED (spaces inside words removed), AMBIGUOUS (spans that read two ways left as printed, the rest repaired) or UNRESOLVED (pieces that fit no known word left as printed, the rest repaired). Clauses that needed nothing are not stored. Replaced on every attempt of step 400; see LetterSpacingRepair.';
COMMENT ON COLUMN gata_run_spaced_clauses.ingestion_run_id IS
    'Run whose structured document holds the clause.';
COMMENT ON COLUMN gata_run_spaced_clauses.clause_no IS
    'Position of the clause among the run''s stored clauses, from 1, in document order.';
COMMENT ON COLUMN gata_run_spaced_clauses.element_index IS
    'MinerU element the clause''s text came from. NULL for a section title, which has no element.';
COMMENT ON COLUMN gata_run_spaced_clauses.outcome IS
    'REPAIRED: spaces inside words removed. AMBIGUOUS: some spans read as two sets of words and were left as printed, the rest repaired. UNRESOLVED: some pieces fit no known word; they and the words joined next to them were left as printed, the rest repaired.';
COMMENT ON COLUMN gata_run_spaced_clauses.original IS
    'The clause as printed in MinerU''s (or the text-layer re-read''s) text.';
COMMENT ON COLUMN gata_run_spaced_clauses.repaired IS
    'The clause as stored in chunk text, with the spans left as printed. Equal to original when nothing could be repaired.';
COMMENT ON COLUMN gata_run_spaced_clauses.spans IS
    'Spans left as printed: for AMBIGUOUS each span that reads two ways ("b e a t": beat, be at), for UNRESOLVED also each run of pieces around one that fits no known word ("Pe te rb il t"). Empty exactly for REPAIRED.';
COMMENT ON COLUMN gata_run_spaced_clauses.fragments IS
    'UNRESOLVED only: the short pieces of its spans that are no word ("Pe", "rb", "il"); the name they spell can be added to the project''s words. Empty otherwise.';
COMMENT ON COLUMN gata_run_spaced_clauses.created IS
    'When step 400 wrote the row.';
