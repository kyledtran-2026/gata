-- GATA question vectors: step 70 embeds the questions of step 60 next to the chunks, and the run
-- record counts them. Each embedding space gets one HNSW index per variant; EmbeddingSpaceService
-- builds them (CONCURRENTLY, so not here) and drops the space's single earlier index once both are valid.
-- Idempotent: can be run again without errors or duplicates.

ALTER TABLE gata_run_embeddings ADD COLUMN IF NOT EXISTS questions INTEGER NOT NULL DEFAULT 0;
ALTER TABLE gata_run_embeddings ADD COLUMN IF NOT EXISTS question_vectors INTEGER NOT NULL DEFAULT 0;

DO $do$
BEGIN
    ALTER TABLE gata_run_embeddings DROP CONSTRAINT IF EXISTS gata_run_embeddings_questions_ck;
    ALTER TABLE gata_run_embeddings
        ADD CONSTRAINT gata_run_embeddings_questions_ck
            CHECK (questions >= 0 AND question_vectors >= 0 AND question_vectors <= vectors);
END;
$do$;

COMMENT ON TABLE gata_run_embeddings IS
    'What step 70 did for a run in one embedding space: the canary check it passed, the build, and how many vectors it embedded or reused, chunk content and questions together. Rewritten by every successful attempt. A release export reads it to prove each document was embedded in the release''s space.';
COMMENT ON COLUMN gata_run_embeddings.vectors IS
    'Vectors the run has in this space after the attempt, CONTENT and QUESTION: embedded + reused + kept.';
COMMENT ON COLUMN gata_run_embeddings.embedded IS
    'Vectors the attempt made by calling the model.';
COMMENT ON COLUMN gata_run_embeddings.reused IS
    'Vectors the attempt copied from an earlier vector of the same text: a chunk of the same document with the same embed_sha256, or any question with the same question_sha256.';
COMMENT ON COLUMN gata_run_embeddings.input_tokens IS
    'Tokens the attempt sent to the model, chunks and questions, counted by the space''s tokenizer.';
COMMENT ON COLUMN gata_run_embeddings.questions IS
    'Questions of the run''s chunks (gata_chunk_questions) when the attempt finished.';
COMMENT ON COLUMN gata_run_embeddings.question_vectors IS
    'QUESTION vectors among vectors; equal to questions after a successful attempt.';

COMMENT ON TABLE gata_chunk_embeddings IS
    'Vectors of chunks: one CONTENT vector per chunk and one QUESTION vector per question of gata_chunk_questions, per space. The column is untyped so every space shares the table; each space has two partial HNSW indexes, gata_chunk_embeddings_s<id>_content_hnsw and _question_hnsw (WHERE space_id = <id> AND active AND variant = ...), which cast to its dimension.';
