-- GATA schema change 13: learning analysis (claude/extraction-learning-plan.md, stage 5). An analysis
-- is a background job: a session in ANALYZING is claimed by one instance with a lease, like a run or
-- a sync, so a second instance never runs it and a crash resumes it elsewhere. Its results are the
-- samples' groups and roles, a report on the session, and proposals.
--
--   gata_learning_proposals.generator  ProposalGenerator  (catalog: proposalGenerator)
--   gata_learning_proposals.status     ProposalStatus     (catalog: proposalStatus)
--   gata_learning_proposals.flags      ProposalFlag       (catalog: proposalFlag; an array, which the
--                                      verifier does not read, so it is checked here with <@)
--
-- Written to run twice: columns, tables and indexes are added if missing, constraints are dropped if
-- they exist and added again, and comments are set again.

-- ---------------------------------------------------------------------------
-- Sessions: the analysis job
-- ---------------------------------------------------------------------------

ALTER TABLE gata_learning_sessions ADD COLUMN IF NOT EXISTS analysis_no INTEGER NOT NULL DEFAULT 0;
ALTER TABLE gata_learning_sessions ADD COLUMN IF NOT EXISTS locked_by VARCHAR(200);
ALTER TABLE gata_learning_sessions ADD COLUMN IF NOT EXISTS lease_expires_at TIMESTAMPTZ;

ALTER TABLE gata_learning_sessions DROP CONSTRAINT IF EXISTS gata_learning_sessions_analysis_no_ck;
ALTER TABLE gata_learning_sessions ADD CONSTRAINT gata_learning_sessions_analysis_no_ck CHECK (analysis_no >= 0);

-- Only a session being analyzed is held by an instance, and a holder always has a lease end.
ALTER TABLE gata_learning_sessions DROP CONSTRAINT IF EXISTS gata_learning_sessions_lease_ck;
ALTER TABLE gata_learning_sessions ADD CONSTRAINT gata_learning_sessions_lease_ck
    CHECK ((locked_by IS NULL) = (lease_expires_at IS NULL)
           AND (locked_by IS NULL OR status = 'ANALYZING'));

-- The job looks for sessions to analyze.
CREATE INDEX IF NOT EXISTS gata_learning_sessions_analyzing_ix
    ON gata_learning_sessions (updated)
    WHERE status = 'ANALYZING';

COMMENT ON COLUMN gata_learning_sessions.analysis_no IS
    'Analyses requested so far, from 1; 0 before the first. Each analysis''s proposals carry its number, so earlier ones are told apart.';
COMMENT ON COLUMN gata_learning_sessions.locked_by IS
    'Instance running the analysis; NULL when none is. Set only while ANALYZING.';
COMMENT ON COLUMN gata_learning_sessions.lease_expires_at IS
    'When the running analysis''s lease ends unless renewed. An expired lease means its instance stopped; another instance takes the analysis over.';

-- ---------------------------------------------------------------------------
-- Samples: groups a person fixed
-- ---------------------------------------------------------------------------

ALTER TABLE gata_learning_samples ADD COLUMN IF NOT EXISTS pin_no INTEGER;

ALTER TABLE gata_learning_samples DROP CONSTRAINT IF EXISTS gata_learning_samples_pin_ck;
ALTER TABLE gata_learning_samples ADD CONSTRAINT gata_learning_samples_pin_ck CHECK (pin_no > 0);

COMMENT ON COLUMN gata_learning_samples.pin_no IS
    'Set when a person moves a sample to a group: samples with the same pin are always grouped together, and samples with different pins never are. A label, not a group number: analysis numbers groups again. NULL: analysis decides.';

-- ---------------------------------------------------------------------------
-- Proposals
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_learning_proposals (
    id                     UUID PRIMARY KEY DEFAULT uuidv7(),
    session_id             UUID NOT NULL
                           REFERENCES gata_learning_sessions (id) ON DELETE CASCADE,
    analysis_no            INTEGER NOT NULL,
    group_no               INTEGER NOT NULL,
    generator              VARCHAR(15) NOT NULL,
    status                 VARCHAR(12) NOT NULL DEFAULT 'PROPOSED',
    source                 TEXT,
    definition             JSONB,
    sha256                 CHAR(64),
    baseline_profile_id    UUID NOT NULL
                           REFERENCES gata_extraction_profiles (id),
    train_score            DOUBLE PRECISION NOT NULL,
    holdout_score          DOUBLE PRECISION,
    baseline_train_score   DOUBLE PRECISION NOT NULL,
    baseline_holdout_score DOUBLE PRECISION,
    agreement              DOUBLE PRECISION,
    baseline_agreement     DOUBLE PRECISION,
    flags                  TEXT[] NOT NULL DEFAULT '{}',
    evidence               JSONB NOT NULL DEFAULT '{}'::jsonb,
    generator_version      VARCHAR(64) NOT NULL,
    model                  VARCHAR(200),
    prompt_version         VARCHAR(64),
    prompt_tokens          INTEGER,
    output_tokens          INTEGER,
    duration_ms            BIGINT NOT NULL,
    accepted_profile_id    UUID
                           REFERENCES gata_extraction_profiles (id),
    created                TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_learning_proposals_group_ck CHECK (group_no > 0 AND analysis_no > 0),
    CONSTRAINT gata_learning_proposals_generator_ck CHECK (generator IN ('EXISTING', 'DETERMINISTIC', 'LLM')),
    CONSTRAINT gata_learning_proposals_status_ck
        CHECK (status IN ('PROPOSED', 'ACCEPTED', 'REJECTED', 'SUPERSEDED')),
    CONSTRAINT gata_learning_proposals_flags_ck
        CHECK (flags <@ ARRAY['UNVALIDATED', 'SMALL_GROUP', 'NOT_BETTER', 'LOWER_AGREEMENT']::text[]),
    -- An existing profile is the proposal itself; a generated one carries its YAML.
    CONSTRAINT gata_learning_proposals_source_ck
        CHECK ((generator = 'EXISTING') = (source IS NULL)
               AND (source IS NULL) = (definition IS NULL)
               AND (source IS NULL) = (sha256 IS NULL)),
    CONSTRAINT gata_learning_proposals_accepted_ck
        CHECK ((status = 'ACCEPTED') = (accepted_profile_id IS NOT NULL)),
    CONSTRAINT gata_learning_proposals_json_ck
        CHECK (jsonb_typeof(evidence) = 'object' AND (definition IS NULL OR jsonb_typeof(definition) = 'object')),
    CONSTRAINT gata_learning_proposals_counts_ck
        CHECK (duration_ms >= 0 AND (prompt_tokens IS NULL OR prompt_tokens >= 0)
               AND (output_tokens IS NULL OR output_tokens >= 0))
);

CREATE INDEX IF NOT EXISTS gata_learning_proposals_session_ix
    ON gata_learning_proposals (session_id, analysis_no, group_no);

COMMENT ON TABLE gata_learning_proposals IS
    'Profiles a learning analysis proposes for one group of samples: the best existing profile (EXISTING) and profiles the generators wrote (DETERMINISTIC, LLM), each scored on the group''s training and holdout samples against the best existing profile. A proposal is not a profile until a person accepts it.';
COMMENT ON COLUMN gata_learning_proposals.id IS
    'Proposal id (UUIDv7).';
COMMENT ON COLUMN gata_learning_proposals.session_id IS
    'Session the proposal belongs to.';
COMMENT ON COLUMN gata_learning_proposals.analysis_no IS
    'Analysis of the session that made it (gata_learning_sessions.analysis_no at the time).';
COMMENT ON COLUMN gata_learning_proposals.group_no IS
    'Group of samples it is for, as that analysis numbered them.';
COMMENT ON COLUMN gata_learning_proposals.generator IS
    'EXISTING (the best-scoring profile the customer may use), DETERMINISTIC (induced from heading shapes), or LLM (written by the chat model).';
COMMENT ON COLUMN gata_learning_proposals.status IS
    'PROPOSED (waiting for review), ACCEPTED (saved as a profile, or chosen when EXISTING), REJECTED, or SUPERSEDED (a later analysis of the session replaced it).';
COMMENT ON COLUMN gata_learning_proposals.source IS
    'Profile YAML of a generated proposal; NULL for EXISTING, which is the baseline profile.';
COMMENT ON COLUMN gata_learning_proposals.definition IS
    'The YAML parsed, as JSON; NULL for EXISTING.';
COMMENT ON COLUMN gata_learning_proposals.sha256 IS
    'SHA-256 of source, so the same YAML from two analyses is recognized; NULL for EXISTING.';
COMMENT ON COLUMN gata_learning_proposals.baseline_profile_id IS
    'Best existing profile on the group''s training samples, which a generated proposal must beat. For EXISTING, the proposed profile itself.';
COMMENT ON COLUMN gata_learning_proposals.train_score IS
    'Mean ProfileScore on the group''s TRAIN samples, each counting equally.';
COMMENT ON COLUMN gata_learning_proposals.holdout_score IS
    'Mean ProfileScore on the group''s HOLDOUT samples; NULL when the group has none (flag UNVALIDATED).';
COMMENT ON COLUMN gata_learning_proposals.baseline_train_score IS
    'train_score of the baseline profile; equal to train_score for EXISTING.';
COMMENT ON COLUMN gata_learning_proposals.baseline_holdout_score IS
    'holdout_score of the baseline profile.';
COMMENT ON COLUMN gata_learning_proposals.agreement IS
    'Mean outline agreement (page labels and contents) on the group''s samples that have either; NULL when none has.';
COMMENT ON COLUMN gata_learning_proposals.baseline_agreement IS
    'agreement of the baseline profile.';
COMMENT ON COLUMN gata_learning_proposals.flags IS
    'Warnings: UNVALIDATED (no holdout samples), SMALL_GROUP (fewer samples than gata.learning.min-group-size), NOT_BETTER (a generated proposal that does not beat the baseline by gata.learning.proposal-margin), LOWER_AGREEMENT (agreement below the baseline''s by more than gata.learning.agreement-tolerance).';
COMMENT ON COLUMN gata_learning_proposals.evidence IS
    'What the proposal rests on, as a JSON object: per-document scores and agreement with each sample''s role, the ranking of existing profiles, and for generated proposals the rules with their support.';
COMMENT ON COLUMN gata_learning_proposals.generator_version IS
    'Version of the generator that made it, changed with any change of its behaviour, so proposals of different versions are not compared as equals.';
COMMENT ON COLUMN gata_learning_proposals.model IS
    'Chat model of an LLM proposal; NULL otherwise.';
COMMENT ON COLUMN gata_learning_proposals.prompt_version IS
    'Prompt version of an LLM proposal; NULL otherwise.';
COMMENT ON COLUMN gata_learning_proposals.prompt_tokens IS
    'Prompt tokens an LLM proposal used over all its rounds; NULL otherwise.';
COMMENT ON COLUMN gata_learning_proposals.output_tokens IS
    'Output tokens an LLM proposal used over all its rounds; NULL otherwise.';
COMMENT ON COLUMN gata_learning_proposals.duration_ms IS
    'Time the generator took for this proposal, scoring included.';
COMMENT ON COLUMN gata_learning_proposals.accepted_profile_id IS
    'Profile version the proposal became when accepted (the baseline itself for EXISTING); NULL otherwise.';
COMMENT ON COLUMN gata_learning_proposals.created IS
    'When the proposal was written.';
