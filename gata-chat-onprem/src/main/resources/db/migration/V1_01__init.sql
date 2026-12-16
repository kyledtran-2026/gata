-- GATA-CHAT database baseline: the extensions its tables and searches use.
-- Requires PostgreSQL 18 (uuidv7()) and the pgvector extension package.
-- Every migration is idempotent, and every table and column it creates has a COMMENT.

CREATE EXTENSION IF NOT EXISTS vector;     -- content and question vectors of loaded releases
CREATE EXTENSION IF NOT EXISTS pg_trgm;    -- partial matching of codes and part numbers
