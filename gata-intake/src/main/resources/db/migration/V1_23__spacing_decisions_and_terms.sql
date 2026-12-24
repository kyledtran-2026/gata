-- Stored readings of letter-spaced clauses (stage 8 of the letter-spacing plan), the DECIDED outcome,
-- and the acronyms step 400 harvests (acronym glossary, stage 1).
-- Idempotent: runs again without error.

-- ------------------------------------------------------------------ DECIDED clauses

ALTER TABLE gata_run_spaced_clauses DROP CONSTRAINT IF EXISTS gata_run_spaced_clauses_outcome_ck;
ALTER TABLE gata_run_spaced_clauses DROP CONSTRAINT IF EXISTS gata_run_spaced_clauses_spans_ck;
ALTER TABLE gata_run_spaced_clauses
    ADD CONSTRAINT gata_run_spaced_clauses_outcome_ck
        CHECK (outcome IN ('REPAIRED', 'AMBIGUOUS', 'UNRESOLVED', 'DECIDED'));
ALTER TABLE gata_run_spaced_clauses
    ADD CONSTRAINT gata_run_spaced_clauses_spans_ck
        CHECK ((outcome IN ('REPAIRED', 'DECIDED')) = (cardinality(spans) = 0));

COMMENT ON COLUMN gata_run_spaced_clauses.outcome IS
    'REPAIRED: spaces inside words removed. AMBIGUOUS: some spans read as two sets of words and were left as printed, the rest repaired. UNRESOLVED: some pieces fit no known word; they and the short word joined next to them were left as printed, the rest repaired. DECIDED: the project''s stored reading (gata_spacing_decisions) was used.';
COMMENT ON COLUMN gata_run_spaced_clauses.spans IS
    'Spans left as printed: for AMBIGUOUS each span that reads two ways ("b e a t": beat, be at), for UNRESOLVED also each run of pieces around one that fits no known word ("Pe te rb il t"). Empty exactly for REPAIRED and DECIDED.';

-- ------------------------------------------------------------------ spacing decisions

CREATE TABLE IF NOT EXISTS gata_spacing_decisions (
    id             UUID PRIMARY KEY DEFAULT uuidv7(),
    project_id     UUID NOT NULL
                   REFERENCES gata_projects (id) ON DELETE CASCADE,
    clause_key     TEXT NOT NULL,
    reading        TEXT NOT NULL,
    source         VARCHAR(10) NOT NULL,
    model          VARCHAR(200),
    prompt_version VARCHAR(64),
    created        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_spacing_decisions_clause_uk UNIQUE (project_id, clause_key),
    CONSTRAINT gata_spacing_decisions_source_ck CHECK (source IN ('MODEL', 'REVIEWER')),
    CONSTRAINT gata_spacing_decisions_model_ck
        CHECK ((source = 'MODEL') = (model IS NOT NULL AND prompt_version IS NOT NULL)),
    CONSTRAINT gata_spacing_decisions_letters_ck
        CHECK (regexp_replace(reading, '\s', '', 'g') = regexp_replace(clause_key, '\s', '', 'g')),
    CONSTRAINT gata_spacing_decisions_changed_ck CHECK (reading <> clause_key)
);

CREATE OR REPLACE TRIGGER gata_spacing_decisions_updated
    BEFORE UPDATE ON gata_spacing_decisions
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_spacing_decisions IS
    'Readings of letter-spaced clauses for every document of a project ("u nd erbody pa rts" read as "underbody parts"), made by the chat model for clauses step 400 left UNRESOLVED or AMBIGUOUS, or by a reviewer. A reading only removes spaces: its characters other than whitespace equal the clause''s. Step 400 applies them before its own readings; see LetterSpacing.';
COMMENT ON COLUMN gata_spacing_decisions.id IS
    'Decision id (UUIDv7), for review and deletion.';
COMMENT ON COLUMN gata_spacing_decisions.project_id IS
    'Project whose documents the decision applies to.';
COMMENT ON COLUMN gata_spacing_decisions.clause_key IS
    'The clause as printed, whitespace runs as one space and no space at either end (LetterSpacing.clauseKey); the same printed clause in any document of the project matches it.';
COMMENT ON COLUMN gata_spacing_decisions.reading IS
    'The clause with the spaces inside its words removed: the text step 400 puts in its place. Same characters as clause_key apart from whitespace, and different from it.';
COMMENT ON COLUMN gata_spacing_decisions.source IS
    'MODEL: the chat model''s reading (POST .../spaced-clauses/decide). REVIEWER: a person''s, which replaces a model''s.';
COMMENT ON COLUMN gata_spacing_decisions.model IS
    'Chat model of a MODEL decision; NULL for a reviewer''s.';
COMMENT ON COLUMN gata_spacing_decisions.prompt_version IS
    'Prompt version (SpacingPrompt.VERSION) of a MODEL decision; NULL for a reviewer''s.';
COMMENT ON COLUMN gata_spacing_decisions.created IS
    'When the decision was first stored.';
COMMENT ON COLUMN gata_spacing_decisions.updated IS
    'When the row was last updated (maintained by trigger).';

-- ------------------------------------------------------------------ harvested acronyms

CREATE TABLE IF NOT EXISTS gata_run_terms (
    ingestion_run_id    UUID NOT NULL
                        REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    short_form          VARCHAR(16) NOT NULL,
    long_form           TEXT NOT NULL,
    long_form_key       TEXT NOT NULL,
    source              VARCHAR(10) NOT NULL,
    occurrences         INTEGER NOT NULL,
    first_element_index INTEGER,
    created             TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_run_terms_pk PRIMARY KEY (ingestion_run_id, short_form, long_form_key),
    CONSTRAINT gata_run_terms_source_ck CHECK (source IN ('TEXT', 'TABLE')),
    CONSTRAINT gata_run_terms_occurrences_ck CHECK (occurrences > 0),
    CONSTRAINT gata_run_terms_element_ck CHECK (first_element_index IS NULL OR first_element_index >= 0)
);

-- A short form across the project's runs (the glossary query).
CREATE INDEX IF NOT EXISTS gata_run_terms_short_form_ix
    ON gata_run_terms (short_form);

COMMENT ON TABLE gata_run_terms IS
    'Acronyms a run''s document defines ("Diesel Particulate Filter (DPF)") as step 400 found them in the repaired text and in abbreviation tables (AcronymHarvester). One row per short form and long form. Replaced on every attempt of step 400; a project''s glossary is these rows over its documents'' active runs.';
COMMENT ON COLUMN gata_run_terms.ingestion_run_id IS
    'Run whose structured document defines the term.';
COMMENT ON COLUMN gata_run_terms.short_form IS
    'The short form as printed ("DPF").';
COMMENT ON COLUMN gata_run_terms.long_form IS
    'The long form as first printed ("Diesel Particulate Filter").';
COMMENT ON COLUMN gata_run_terms.long_form_key IS
    'The long form in lower case with whitespace runs as one space: definitions differing only in case count as one.';
COMMENT ON COLUMN gata_run_terms.source IS
    'TEXT: a definition in running text, the short form in parentheses after the long form or the reverse. TABLE: a row of an abbreviation table.';
COMMENT ON COLUMN gata_run_terms.occurrences IS
    'Times the document defines the short form with this long form.';
COMMENT ON COLUMN gata_run_terms.first_element_index IS
    'MinerU element of the first definition. NULL when it is a section title, which has no element.';
COMMENT ON COLUMN gata_run_terms.created IS
    'When step 400 wrote the row.';
