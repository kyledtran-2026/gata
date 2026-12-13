-- A project's decisions on hyphenated word forms its documents' vocabulary could not decide, by the
-- chat model or a reviewer. Step 30 applies them before TextRepair's own rules (rule DECIDED).

CREATE TABLE IF NOT EXISTS gata_split_word_decisions (
    project_id     UUID NOT NULL
                   REFERENCES gata_projects (id) ON DELETE CASCADE,
    form_key       TEXT NOT NULL,
    form           TEXT NOT NULL,
    joined         TEXT NOT NULL,
    decision       VARCHAR(10) NOT NULL,
    source         VARCHAR(10) NOT NULL,
    model          VARCHAR(200),
    prompt_version VARCHAR(20),
    decided_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_split_word_decisions_pk PRIMARY KEY (project_id, form_key),
    CONSTRAINT gata_split_word_decisions_decision_ck CHECK (decision IN ('JOIN', 'KEEP')),
    CONSTRAINT gata_split_word_decisions_source_ck CHECK (source IN ('MODEL', 'REVIEWER')),
    CONSTRAINT gata_split_word_decisions_model_ck
        CHECK ((source = 'MODEL') = (model IS NOT NULL AND prompt_version IS NOT NULL))
);

COMMENT ON TABLE gata_split_word_decisions IS
    'Decisions on hyphenated word forms ("hydrau-lic") for every document of a project: JOIN (a word broken at a line end) or KEEP. Made by the chat model for forms TextRepair left UNDECIDED, or by a reviewer for any form. Step 30 applies them ahead of its own rules.';
COMMENT ON COLUMN gata_split_word_decisions.project_id IS
    'Project whose documents the decision applies to.';
COMMENT ON COLUMN gata_split_word_decisions.form_key IS
    'The form in lower case without a space after the hyphen, as in gata_run_split_words.form_key.';
COMMENT ON COLUMN gata_split_word_decisions.form IS
    'The form as printed, for display.';
COMMENT ON COLUMN gata_split_word_decisions.joined IS
    'The form without the hyphen, for display.';
COMMENT ON COLUMN gata_split_word_decisions.decision IS
    'JOIN: remove the hyphen wherever the form occurs. KEEP: leave the form as printed.';
COMMENT ON COLUMN gata_split_word_decisions.source IS
    'MODEL: the chat model answered for the form. REVIEWER: set through the API; never replaced by a model answer.';
COMMENT ON COLUMN gata_split_word_decisions.model IS
    'Chat model that decided; NULL for a reviewer.';
COMMENT ON COLUMN gata_split_word_decisions.prompt_version IS
    'Fingerprint of the prompt and schema the model was asked with (SplitWordPrompt.VERSION); NULL for a reviewer.';
COMMENT ON COLUMN gata_split_word_decisions.decided_at IS
    'When the decision was made or last changed.';

-- gata_run_split_words records a project decision as rule DECIDED.
ALTER TABLE gata_run_split_words DROP CONSTRAINT IF EXISTS gata_run_split_words_rule_ck;
ALTER TABLE gata_run_split_words ADD CONSTRAINT gata_run_split_words_rule_ck
    CHECK (rule IN ('VOCABULARY', 'HYPHENATED_MORE_COMMON', 'RECURRING_COMPOUND', 'PREFIX', 'UNSEEN', 'DECIDED'));

COMMENT ON COLUMN gata_run_split_words.rule IS
    'Why: VOCABULARY (joined word appears at least as often; JOIN), HYPHENATED_MORE_COMMON (KEEP), RECURRING_COMPOUND (joined never appears, form recurs; KEEP), PREFIX (first part is a prefix such as re- or pre-; UNDECIDED), UNSEEN (UNDECIDED), DECIDED (the project''s decision in gata_split_word_decisions; JOIN or KEEP).';
