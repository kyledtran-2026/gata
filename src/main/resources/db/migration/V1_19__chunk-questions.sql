-- GATA hypothetical questions: what step 60 writes for each chunk (gata_chunk_question_sets,
-- gata_chunk_questions), and the rule that no question vector outlives its question.
-- Idempotent: can be run again without errors or duplicates.

-- ---------------------------------------------------------------------------
-- Step catalog
-- ---------------------------------------------------------------------------

INSERT INTO gata_ingestion_steps (id, code, description) VALUES
    (60, 'q_and_a', 'Hypothetical questions written for each chunk by the chat model (HyPE)')
ON CONFLICT (id) DO UPDATE
    SET code        = EXCLUDED.code,
        description = EXCLUDED.description;

-- ---------------------------------------------------------------------------
-- Question sets: one per chunk that was given questions
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_chunk_question_sets (
    chunk_id            UUID PRIMARY KEY
                        REFERENCES gata_chunks (id) ON DELETE CASCADE,
    ingestion_run_id    UUID NOT NULL
                        REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    status              VARCHAR(10) NOT NULL,
    question_profile_id UUID NOT NULL
                        REFERENCES gata_question_profiles (id),
    requested           SMALLINT NOT NULL,
    generated           SMALLINT NOT NULL,
    model               VARCHAR(200) NOT NULL,
    prompt_version      CHAR(12) NOT NULL,
    duration_ms         INTEGER NOT NULL DEFAULT 0,
    prompt_tokens       INTEGER,
    output_tokens       INTEGER,
    reasoning_chars     INTEGER NOT NULL DEFAULT 0,
    reused_from         UUID,
    error               TEXT,
    created             TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_chunk_question_sets_status_ck CHECK (status IN ('DONE', 'FAILED')),
    CONSTRAINT gata_chunk_question_sets_requested_ck CHECK (requested BETWEEN 1 AND 20),
    CONSTRAINT gata_chunk_question_sets_generated_ck CHECK (generated BETWEEN 0 AND requested),
    CONSTRAINT gata_chunk_question_sets_outcome_ck
        CHECK ((status = 'DONE' AND generated > 0 AND error IS NULL)
            OR (status = 'FAILED' AND generated = 0 AND error IS NOT NULL)),
    CONSTRAINT gata_chunk_question_sets_cost_ck
        CHECK (duration_ms >= 0 AND reasoning_chars >= 0
               AND (prompt_tokens IS NULL OR prompt_tokens >= 0)
               AND (output_tokens IS NULL OR output_tokens >= 0))
);

-- Step 60 reads and changes a run's sets together.
CREATE INDEX IF NOT EXISTS gata_chunk_question_sets_run_ix
    ON gata_chunk_question_sets (ingestion_run_id);

COMMENT ON TABLE gata_chunk_question_sets IS
    'What step 60 did for one chunk: the questions it was asked for, the audience, model, and prompt that wrote them, and their cost, or why the answer could not be used. Deleted with its chunk. The questions are in gata_chunk_questions.';
COMMENT ON COLUMN gata_chunk_question_sets.chunk_id IS
    'Chunk the questions were written for.';
COMMENT ON COLUMN gata_chunk_question_sets.ingestion_run_id IS
    'Run of the chunk, copied so step 60 finds a run''s sets without a join.';
COMMENT ON COLUMN gata_chunk_question_sets.status IS
    'DONE: questions stored. FAILED: the model''s answer could not be used (cut off twice, invalid JSON, no usable question); the chunk is still found by its content, and the next step 60 attempt tries again.';
COMMENT ON COLUMN gata_chunk_question_sets.question_profile_id IS
    'Question profile version whose audience the questions were written for.';
COMMENT ON COLUMN gata_chunk_question_sets.requested IS
    'Questions asked for: the extraction profile''s questions.perChunk when the set was made or last trimmed. A set asked for fewer than the current perChunk is generated again.';
COMMENT ON COLUMN gata_chunk_question_sets.generated IS
    'Questions stored, at most requested; fewer when the passage did not support more. 0 for FAILED.';
COMMENT ON COLUMN gata_chunk_question_sets.model IS
    'Chat model that wrote the questions, as configured (gata.llm.chat.model).';
COMMENT ON COLUMN gata_chunk_question_sets.prompt_version IS
    'Fingerprint of the prompts, schema shape, and the profile''s audience and examples (QuestionPrompt.version). A STALE refresh regenerates sets whose model or prompt version differs from the current ones.';
COMMENT ON COLUMN gata_chunk_question_sets.duration_ms IS
    'Time in the model calls, a retry after a cut-off included; 0 for a set copied from an earlier chunk.';
COMMENT ON COLUMN gata_chunk_question_sets.prompt_tokens IS
    'Tokens of the request, when the server reported usage; NULL for a copied set.';
COMMENT ON COLUMN gata_chunk_question_sets.output_tokens IS
    'Tokens generated, reasoning included, when the server reported usage; NULL for a copied set.';
COMMENT ON COLUMN gata_chunk_question_sets.reasoning_chars IS
    'Length of the reasoning the server returned apart from the answer; 0 when the model did not reason.';
COMMENT ON COLUMN gata_chunk_question_sets.reused_from IS
    'Chunk of an earlier run of the same document whose set was copied, because its text, model, and prompt version were the same. No foreign key: the earlier run may be deleted. NULL when the model was called.';
COMMENT ON COLUMN gata_chunk_question_sets.error IS
    'Why a FAILED set failed.';
COMMENT ON COLUMN gata_chunk_question_sets.created IS
    'When the set was written; a refresh ALL regenerates sets written before it was requested.';

-- ---------------------------------------------------------------------------
-- Questions
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gata_chunk_questions (
    chunk_id        UUID NOT NULL
                    REFERENCES gata_chunk_question_sets (chunk_id) ON DELETE CASCADE,
    question_no     SMALLINT NOT NULL,
    question        TEXT NOT NULL,
    question_sha256 CHAR(64) NOT NULL,
    PRIMARY KEY (chunk_id, question_no),
    CONSTRAINT gata_chunk_questions_no_ck CHECK (question_no BETWEEN 1 AND 20),
    CONSTRAINT gata_chunk_questions_text_ck CHECK (btrim(question) <> ''),
    CONSTRAINT gata_chunk_questions_sha_ck
        CHECK (question_sha256 = encode(sha256(convert_to(question, 'UTF8')), 'hex'))
);

-- Step 70 reuses an earlier vector of the same question text.
CREATE INDEX IF NOT EXISTS gata_chunk_questions_sha_ix
    ON gata_chunk_questions (question_sha256);

COMMENT ON TABLE gata_chunk_questions IS
    'Hypothetical questions written by step 60, most likely first. Step 70 embeds each as a QUESTION vector of its chunk with variant_no = question_no; a release carrying N questions per chunk carries question_no <= N.';
COMMENT ON COLUMN gata_chunk_questions.chunk_id IS
    'Chunk (and question set) the question belongs to.';
COMMENT ON COLUMN gata_chunk_questions.question_no IS
    'Position in the model''s answer after cleaning, from 1; the most likely question is 1.';
COMMENT ON COLUMN gata_chunk_questions.question IS
    'The question, cleaned: whitespace collapsed, list markers removed.';
COMMENT ON COLUMN gata_chunk_questions.question_sha256 IS
    'SHA-256 of question, checked by a constraint. Step 70 copies an earlier vector of the same text instead of calling the model.';

-- ---------------------------------------------------------------------------
-- A question vector goes with its question
-- ---------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION gata_chunk_questions_drop_vector() RETURNS trigger
LANGUAGE plpgsql AS $fn$
BEGIN
    DELETE FROM gata_chunk_embeddings e
    WHERE e.chunk_id = OLD.chunk_id
      AND e.variant = 'QUESTION'
      AND e.variant_no = OLD.question_no;
    RETURN NULL;
END;
$fn$;

COMMENT ON FUNCTION gata_chunk_questions_drop_vector() IS
    'Trigger function that deletes the QUESTION vectors (every space) of a deleted question, so a vector never stands for a question that was trimmed, regenerated, or turned off. Vectors reference the chunk, not the question, so a foreign key cannot do this.';

CREATE OR REPLACE TRIGGER gata_chunk_questions_drop_vector
    AFTER DELETE ON gata_chunk_questions
    FOR EACH ROW EXECUTE FUNCTION gata_chunk_questions_drop_vector();
