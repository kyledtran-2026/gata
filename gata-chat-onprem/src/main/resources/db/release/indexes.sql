-- Keys and indexes of one loaded release, built after its tables are filled: one build over all rows
-- is faster than keeping an index up to date during the load, and gives a compact index.

ALTER TABLE ${schema}.documents ADD PRIMARY KEY (id);
ALTER TABLE ${schema}.sections ADD PRIMARY KEY (document_id, section_no);
ALTER TABLE ${schema}.chunks ADD PRIMARY KEY (id);
ALTER TABLE ${schema}.chunks ADD UNIQUE (document_id, ordinal);
ALTER TABLE ${schema}.questions ADD PRIMARY KEY (chunk_id, question_no);
ALTER TABLE ${schema}.images ADD PRIMARY KEY (id);
ALTER TABLE ${schema}.chunk_images ADD PRIMARY KEY (chunk_id, position);

-- Words, and codes such as "MS51957-28" that the English parser splits apart
CREATE INDEX chunks_tsv_ix ON ${schema}.chunks USING gin (tsv);
CREATE INDEX chunks_trgm_ix ON ${schema}.chunks USING gin (text gin_trgm_ops);

-- GATA-Intake's index type and build settings, so a search finds what its evaluation found
CREATE INDEX chunk_vectors_hnsw_ix ON ${schema}.chunk_vectors
    USING hnsw (embedding halfvec_cosine_ops) WITH (m = 16, ef_construction = 64);
CREATE INDEX question_vectors_hnsw_ix ON ${schema}.question_vectors
    USING hnsw (embedding halfvec_cosine_ops) WITH (m = 16, ef_construction = 64);

-- The planner needs row counts at once; autovacuum would gather them a minute later.
ANALYZE ${schema}.documents, ${schema}.sections, ${schema}.chunks, ${schema}.chunk_vectors,
    ${schema}.questions, ${schema}.question_vectors, ${schema}.images, ${schema}.chunk_images;
