-- TextRepair's SPELLED rule: a hyphenated form whose joined word the spelling dictionary or the
-- project knows, and not both parts, is joined. Idempotent: runs again without error.

ALTER TABLE gata_run_split_words DROP CONSTRAINT IF EXISTS gata_run_split_words_rule_ck;
ALTER TABLE gata_run_split_words ADD CONSTRAINT gata_run_split_words_rule_ck
    CHECK (rule IN ('VOCABULARY', 'HYPHENATED_MORE_COMMON', 'SPELLED', 'RECURRING_COMPOUND', 'PREFIX', 'UNSEEN',
                    'DECIDED'));

COMMENT ON COLUMN gata_run_split_words.rule IS
    'Why: VOCABULARY (joined word appears at least as often; JOIN), HYPHENATED_MORE_COMMON (KEEP), SPELLED (joined word never appears, but the spelling dictionary or the project''s words know it and not both parts; JOIN), RECURRING_COMPOUND (joined word never appears, form recurs; KEEP), PREFIX (first part is a prefix such as re- or pre-; UNDECIDED), UNSEEN (UNDECIDED), DECIDED (the project''s decision in gata_split_word_decisions; JOIN or KEEP).';
COMMENT ON COLUMN gata_run_split_words.joined_count IS
    'Times the joined word appears as a word anywhere in the document, table cells included: the evidence for JOIN by VOCABULARY. 0 for a SPELLED join.';
