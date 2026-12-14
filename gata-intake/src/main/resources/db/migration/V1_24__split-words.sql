-- Hyphenated word forms found in a run's document, and whether step 30 rejoined them.
-- Written by step 30 from StructuredDocument.splitWords(); every attempt replaces the run's rows.

CREATE TABLE IF NOT EXISTS gata_run_split_words (
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    form_key         TEXT NOT NULL,
    form             TEXT NOT NULL,
    joined           TEXT NOT NULL,
    decision         VARCHAR(10) NOT NULL,
    rule             VARCHAR(30) NOT NULL,
    occurrences      INTEGER NOT NULL,
    joined_count     INTEGER NOT NULL,
    element_indexes  INTEGER[] NOT NULL DEFAULT '{}',
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_run_split_words_pk PRIMARY KEY (ingestion_run_id, form_key),
    CONSTRAINT gata_run_split_words_decision_ck CHECK (decision IN ('JOIN', 'KEEP', 'UNDECIDED')),
    CONSTRAINT gata_run_split_words_rule_ck
        CHECK (rule IN ('VOCABULARY', 'HYPHENATED_MORE_COMMON', 'RECURRING_COMPOUND', 'PREFIX', 'UNSEEN')),
    CONSTRAINT gata_run_split_words_counts_ck CHECK (occurrences > 0 AND joined_count >= 0)
);

-- Looking a form up across a project's runs (review, and decisions shared by documents).
CREATE INDEX IF NOT EXISTS gata_run_split_words_form_ix
    ON gata_run_split_words (form_key);

COMMENT ON TABLE gata_run_split_words IS
    'Hyphenated word forms in a run''s document ("STA-TOR") and what step 30 did with each: JOIN (a word broken at a line end, hyphen removed), KEEP, or UNDECIDED (left as printed). Decided per form from the document''s own vocabulary; see TextRepair.';
COMMENT ON COLUMN gata_run_split_words.ingestion_run_id IS
    'Run whose structured document holds the form.';
COMMENT ON COLUMN gata_run_split_words.form_key IS
    'The form in lower case without a space after the hyphen ("sta-tor"); occurrences differing only in those count as one form.';
COMMENT ON COLUMN gata_run_split_words.form IS
    'The form as first printed, with the hyphen ("STA-TOR").';
COMMENT ON COLUMN gata_run_split_words.joined IS
    'The form without the hyphen, in the first occurrence''s case ("STATOR"): the text a JOIN puts in its place.';
COMMENT ON COLUMN gata_run_split_words.decision IS
    'JOIN: every occurrence replaced by joined in chunk text. KEEP: a hyphenated word of the document. UNDECIDED: left as printed because the document alone cannot tell.';
COMMENT ON COLUMN gata_run_split_words.rule IS
    'Why: VOCABULARY (joined word appears at least as often; JOIN), HYPHENATED_MORE_COMMON (KEEP), RECURRING_COMPOUND (joined never appears, form recurs; KEEP), PREFIX (first part is a prefix such as re- or pre-; UNDECIDED), UNSEEN (UNDECIDED).';
COMMENT ON COLUMN gata_run_split_words.occurrences IS
    'Times the form appears in repaired text: prose, admonitions, lists, captions, footnotes, figure text, contents entries, section titles. Not table cells, code, or equations.';
COMMENT ON COLUMN gata_run_split_words.joined_count IS
    'Times the joined word appears as a word anywhere in the document, table cells included: the evidence for JOIN.';
COMMENT ON COLUMN gata_run_split_words.element_indexes IS
    'MinerU element indexes whose text holds the form, ascending. A section title has no element and adds none.';
COMMENT ON COLUMN gata_run_split_words.created IS
    'When step 30 wrote the row.';
