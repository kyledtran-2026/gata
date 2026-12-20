-- GATA schema change 12: learning sessions (claude/extraction-learning-plan.md). A session is one
-- attempt to choose extraction profiles for a project: while it is open the project is in LEARNING
-- mode, its new uploads stop after parsing and become samples, and analysis proposes profiles for
-- them. The session and its samples are kept after it closes, so a project's profile choice can be
-- explained later.
--
--   gata_learning_sessions.kind            LearningSessionKind   (catalog: learningSessionKind)
--   gata_learning_sessions.status          LearningStatus        (catalog: learningStatus)
--   gata_learning_sessions.method          ProposalMethod        (catalog: proposalMethod)
--   gata_learning_samples.role             SampleRole            (catalog: sampleRole)
--   gata_learning_samples.excluded_reason  SampleExclusion       (catalog: sampleExclusion)
--
-- Written to run twice: tables and indexes are created if missing, the trigger is replaced, and
-- comments are set again.

-- ---------------------------------------------------------------------------
-- Sessions
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_learning_sessions (
    id          UUID PRIMARY KEY DEFAULT uuidv7(),
    project_id  UUID NOT NULL
                REFERENCES gata_projects (id) ON DELETE CASCADE,
    kind        VARCHAR(30) NOT NULL DEFAULT 'EXTRACTION_PROFILE',
    status      VARCHAR(12) NOT NULL DEFAULT 'COLLECTING',
    method      VARCHAR(15) NOT NULL DEFAULT 'DETERMINISTIC',
    error       TEXT,
    report      JSONB,
    created     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated     TIMESTAMPTZ NOT NULL DEFAULT now(),
    analyzed_at TIMESTAMPTZ,
    closed_at   TIMESTAMPTZ,
    CONSTRAINT gata_learning_sessions_kind_ck CHECK (kind IN ('EXTRACTION_PROFILE')),
    CONSTRAINT gata_learning_sessions_status_ck
        CHECK (status IN ('COLLECTING', 'ANALYZING', 'PROPOSED', 'APPLIED', 'CANCELLED')),
    CONSTRAINT gata_learning_sessions_method_ck CHECK (method IN ('DETERMINISTIC', 'LLM', 'BOTH')),
    CONSTRAINT gata_learning_sessions_closed_ck
        CHECK ((status IN ('APPLIED', 'CANCELLED')) = (closed_at IS NOT NULL)),
    CONSTRAINT gata_learning_sessions_report_ck CHECK (report IS NULL OR jsonb_typeof(report) = 'object')
);

-- At most one open session per project: the open session owns the project's hold point.
CREATE UNIQUE INDEX IF NOT EXISTS gata_learning_sessions_open_uk
    ON gata_learning_sessions (project_id)
    WHERE status IN ('COLLECTING', 'ANALYZING', 'PROPOSED');

CREATE INDEX IF NOT EXISTS gata_learning_sessions_project_ix
    ON gata_learning_sessions (project_id, created DESC);

CREATE OR REPLACE TRIGGER gata_learning_sessions_updated
    BEFORE UPDATE ON gata_learning_sessions
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_learning_sessions IS
    'Learning sessions: one attempt to choose extraction profiles for a project from sample documents. While a session is open (COLLECTING, ANALYZING, PROPOSED) the project is in LEARNING mode and the session owns its hold point. Kept after it closes, as the record of how the project''s profiles were chosen.';
COMMENT ON COLUMN gata_learning_sessions.id IS
    'Session id (UUIDv7).';
COMMENT ON COLUMN gata_learning_sessions.project_id IS
    'Project the session chooses profiles for.';
COMMENT ON COLUMN gata_learning_sessions.kind IS
    'What the session learns: EXTRACTION_PROFILE.';
COMMENT ON COLUMN gata_learning_sessions.status IS
    'COLLECTING (hold set, samples uploaded and parsed); ANALYZING (a job builds groups and proposals); PROPOSED (proposals ready for review); APPLIED (candidates set, hold cleared, runs released); CANCELLED (hold cleared, runs released or left held).';
COMMENT ON COLUMN gata_learning_sessions.method IS
    'How new profiles are proposed: DETERMINISTIC (induction from heading shapes), LLM (written by the chat model), or BOTH, compared on the same samples.';
COMMENT ON COLUMN gata_learning_sessions.error IS
    'Why the last analysis failed; the session is back in COLLECTING. NULL after a successful analysis.';
COMMENT ON COLUMN gata_learning_sessions.report IS
    'The last analysis report as a JSON object: groups, proposals and their scores. Frozen when the session is applied.';
COMMENT ON COLUMN gata_learning_sessions.created IS
    'When the session was started.';
COMMENT ON COLUMN gata_learning_sessions.updated IS
    'When the row was last updated (maintained by trigger).';
COMMENT ON COLUMN gata_learning_sessions.analyzed_at IS
    'When the last analysis finished; NULL before the first.';
COMMENT ON COLUMN gata_learning_sessions.closed_at IS
    'When the session was applied or cancelled; NULL while open.';

-- ---------------------------------------------------------------------------
-- Samples
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_learning_samples (
    session_id      UUID NOT NULL
                    REFERENCES gata_learning_sessions (id) ON DELETE CASCADE,
    document_id     UUID NOT NULL
                    REFERENCES gata_documents (id) ON DELETE CASCADE,
    run_id          UUID
                    REFERENCES gata_ingestion_runs (id) ON DELETE SET NULL,
    role            VARCHAR(8),
    group_no        INTEGER,
    excluded_reason VARCHAR(20),
    added           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_learning_samples_pk PRIMARY KEY (session_id, document_id),
    CONSTRAINT gata_learning_samples_role_ck CHECK (role IN ('TRAIN', 'HOLDOUT')),
    CONSTRAINT gata_learning_samples_group_ck CHECK (group_no > 0),
    CONSTRAINT gata_learning_samples_excluded_ck
        CHECK (excluded_reason IN ('NO_STRUCTURE', 'PARSE_FAILED', 'IMAGE', 'EXCLUDED_BY_USER')),
    CONSTRAINT gata_learning_samples_grouped_ck CHECK (excluded_reason IS NULL OR group_no IS NULL)
);

CREATE INDEX IF NOT EXISTS gata_learning_samples_document_ix
    ON gata_learning_samples (document_id);

COMMENT ON TABLE gata_learning_samples IS
    'Documents a learning session learns from, with the run whose parsing output is used, and after analysis the group and role each was given or why it was left out.';
COMMENT ON COLUMN gata_learning_samples.session_id IS
    'Session the document is a sample of.';
COMMENT ON COLUMN gata_learning_samples.document_id IS
    'Sample document.';
COMMENT ON COLUMN gata_learning_samples.run_id IS
    'Run whose parsing output (step 200 or 210) is used: the document''s newest run when it was added. NULL once that run is deleted.';
COMMENT ON COLUMN gata_learning_samples.role IS
    'TRAIN (generators see it) or HOLDOUT (only scores proposals); NULL before the first analysis and for excluded samples.';
COMMENT ON COLUMN gata_learning_samples.group_no IS
    'Document family the last analysis put the sample in, from 1; NULL before analysis and for excluded samples.';
COMMENT ON COLUMN gata_learning_samples.excluded_reason IS
    'Why the sample is left out: NO_STRUCTURE (no headings to learn from), PARSE_FAILED, IMAGE (an image has no parsing step), EXCLUDED_BY_USER. NULL when it is used.';
COMMENT ON COLUMN gata_learning_samples.added IS
    'When the document became a sample.';
