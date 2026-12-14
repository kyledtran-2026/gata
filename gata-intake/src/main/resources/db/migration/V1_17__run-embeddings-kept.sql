-- GATA run embeddings: count the vectors a run already had when step 70 started, apart from the
-- ones the attempt embedded or reused.
-- Idempotent: can be run again without errors or duplicates.

ALTER TABLE gata_run_embeddings ADD COLUMN IF NOT EXISTS kept INTEGER NOT NULL DEFAULT 0;

DO $do$
BEGIN
    ALTER TABLE gata_run_embeddings DROP CONSTRAINT IF EXISTS gata_run_embeddings_counts_ck;
    ALTER TABLE gata_run_embeddings
        ADD CONSTRAINT gata_run_embeddings_counts_ck
            CHECK (chunks >= 0 AND embedded >= 0 AND reused >= 0 AND kept >= 0 AND input_tokens >= 0
                   AND vectors = embedded + reused + kept);
END;
$do$;

COMMENT ON COLUMN gata_run_embeddings.vectors IS
    'Vectors the run has in this space after the attempt: embedded + reused + kept.';
COMMENT ON COLUMN gata_run_embeddings.embedded IS
    'Vectors the attempt made by calling the model.';
COMMENT ON COLUMN gata_run_embeddings.reused IS
    'Vectors the attempt copied from an earlier run of the same document with the same embed_sha256.';
COMMENT ON COLUMN gata_run_embeddings.kept IS
    'Vectors the run already had when the attempt started: stored by an earlier attempt that stopped part way, or by an earlier run of the step that is being run again.';
COMMENT ON COLUMN gata_run_embeddings.input_tokens IS
    'Tokens the attempt sent to the model (sum of token_count of the chunks it embedded).';
