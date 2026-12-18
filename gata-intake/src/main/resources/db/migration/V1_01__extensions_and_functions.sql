-- GATA schema 1/10: extensions and the helper functions that tables, constraints, and triggers use.
-- Requires PostgreSQL 18 (uuidv7()) and the pgvector extension package.
--
-- Extensions keep IF NOT EXISTS: an image or a DBA may have created them before Flyway runs.

-- ---------------------------------------------------------------------------
-- Extensions
-- ---------------------------------------------------------------------------

CREATE EXTENSION IF NOT EXISTS vector;     -- embeddings
CREATE EXTENSION IF NOT EXISTS pg_trgm;    -- fuzzy and partial matching of codes and part numbers
CREATE EXTENSION IF NOT EXISTS unaccent;   -- accent-insensitive search on technical text

-- ---------------------------------------------------------------------------
-- Generic trigger functions
-- ---------------------------------------------------------------------------

CREATE FUNCTION gata_set_updated() RETURNS trigger
LANGUAGE plpgsql AS $fn$
BEGIN
    NEW.updated := now();
    RETURN NEW;
END;
$fn$;

COMMENT ON FUNCTION gata_set_updated() IS
    'Trigger function that sets the updated column to now() on every UPDATE.';

CREATE FUNCTION gata_reject_update() RETURNS trigger
LANGUAGE plpgsql AS $fn$
BEGIN
    RAISE EXCEPTION 'Rows of % cannot be changed; insert new rows instead', TG_TABLE_NAME
        USING ERRCODE = 'restrict_violation';
END;
$fn$;

COMMENT ON FUNCTION gata_reject_update() IS
    'Trigger function that rejects every UPDATE, for tables whose rows are a fixed record.';

-- ---------------------------------------------------------------------------
-- Functions used by constraints and generated columns
-- ---------------------------------------------------------------------------

CREATE FUNCTION gata_is_ascending(arr INTEGER[]) RETURNS BOOLEAN
LANGUAGE sql IMMUTABLE AS $fn$
SELECT coalesce(bool_and(arr[i] < arr[i + 1]), true)
FROM generate_series(1, cardinality(arr) - 1) AS i
$fn$;

COMMENT ON FUNCTION gata_is_ascending(INTEGER[]) IS
    'True when the array is strictly ascending. Used to validate step lists.';

-- The first and last pipeline steps, named once for every constraint, index, and view that needs
-- them. Java names them in net.peaxy.gata.intake.ingestion.step.Steps; StepsTest checks the two agree.
CREATE FUNCTION gata_first_step() RETURNS INTEGER
LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $fn$
SELECT 100
$fn$;

COMMENT ON FUNCTION gata_first_step() IS
    'Id of the first step of every step list: upload (100). A run is created standing on it, DONE.';

CREATE FUNCTION gata_last_step() RETURNS INTEGER
LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $fn$
SELECT 1000
$fn$;

COMMENT ON FUNCTION gata_last_step() IS
    'Id of the last step of every step list: completed (1000). A run standing on it with DONE is complete.';

CREATE FUNCTION gata_spec_quote(s TEXT) RETURNS TEXT
LANGUAGE sql IMMUTABLE STRICT AS $fn$
SELECT '"' || replace(replace(replace(replace(s, '\', '\\'), '"', '\"'), E'\n', '\n'), E'\r', '\r') || '"'
$fn$;

COMMENT ON FUNCTION gata_spec_quote(TEXT) IS
    'Quotes a value for the canonical spec text exactly as EmbeddingSpec.quote does in Java: backslash, double quote, newline, and carriage return escaped, the whole in double quotes.';

CREATE FUNCTION gata_embedding_spec_canonical(spec_version SMALLINT, model_id TEXT, model_revision TEXT,
                                              dimension INTEGER, pooling TEXT, normalized BOOLEAN,
                                              distance TEXT, document_template TEXT,
                                              tokenizer_sha256 TEXT) RETURNS TEXT
LANGUAGE sql IMMUTABLE STRICT AS $fn$
SELECT CASE spec_version
           WHEN 1 THEN 'specVersion=1' || E'\n'
               || 'modelId=' || gata_spec_quote(model_id) || E'\n'
               || 'modelRevision=' || gata_spec_quote(model_revision) || E'\n'
               || 'dimension=' || dimension || E'\n'
               || 'pooling=' || pooling || E'\n'
               || 'normalized=' || normalized || E'\n'
               || 'distance=' || distance || E'\n'
               || 'documentTemplate=' || gata_spec_quote(document_template) || E'\n'
               || 'tokenizerSha256=' || gata_spec_quote(tokenizer_sha256) || E'\n'
       END
$fn$;

COMMENT ON FUNCTION gata_embedding_spec_canonical(SMALLINT, TEXT, TEXT, INTEGER, TEXT, BOOLEAN, TEXT, TEXT, TEXT) IS
    'The canonical spec text of an embedding space, built from its columns exactly as EmbeddingSpec.canonical() builds it in Java. NULL for an unknown spec version, which fails the CHECK that uses it. A new spec version adds a WHEN branch here.';

CREATE FUNCTION gata_chunk_embed_text(header TEXT, body TEXT) RETURNS TEXT
LANGUAGE sql IMMUTABLE STRICT AS $fn$
SELECT CASE WHEN header = '' THEN body ELSE header || E'\n\n' || body END
$fn$;

COMMENT ON FUNCTION gata_chunk_embed_text(TEXT, TEXT) IS
    'The text a chunk is embedded as: its header, a blank line, and its text; the text alone when there is no header. ChunkText.embedText builds the same string in Java, and embed_sha256 is its hash.';

-- Shared by every table that stores vectors of an embedding space. Resolves gata_embedding_spaces
-- when it runs, so it can be created before that table.
CREATE FUNCTION gata_check_embedding_dimension() RETURNS trigger
LANGUAGE plpgsql AS $fn$
DECLARE
    expected INTEGER;
BEGIN
    SELECT dimension INTO expected FROM gata_embedding_spaces WHERE id = NEW.space_id;
    IF expected IS NOT NULL AND vector_dims(NEW.embedding) <> expected THEN
        RAISE EXCEPTION 'Vector of % dimensions for embedding space % of % dimensions',
            vector_dims(NEW.embedding), NEW.space_id, expected
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$fn$;

COMMENT ON FUNCTION gata_check_embedding_dimension() IS
    'Trigger function that rejects a vector whose length differs from its space''s dimension. The vector columns are untyped so one table holds every space; this restores the length check a typed column would give. A missing space is left to the foreign key.';
