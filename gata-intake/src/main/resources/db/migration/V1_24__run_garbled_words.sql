-- The garbled-text report of step 400 (stage 9 of the letter-spacing plan): words of texts that read
-- as garble after the repairs, with the spelling dictionary's suggestions. Report only: no text is
-- changed from it. Idempotent: runs again without error.

CREATE TABLE IF NOT EXISTS gata_run_garbled_words (
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    word             TEXT NOT NULL,
    occurrences      INTEGER NOT NULL,
    element_indexes  INTEGER[] NOT NULL DEFAULT '{}',
    suggestions      TEXT[] NOT NULL DEFAULT '{}',
    in_document      TEXT[] NOT NULL DEFAULT '{}',
    suggested        BOOLEAN NOT NULL,
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_run_garbled_words_pk PRIMARY KEY (ingestion_run_id, word),
    CONSTRAINT gata_run_garbled_words_occurrences_ck CHECK (occurrences > 0),
    CONSTRAINT gata_run_garbled_words_suggested_ck CHECK (suggested OR cardinality(suggestions) = 0),
    CONSTRAINT gata_run_garbled_words_in_document_ck CHECK (in_document <@ suggestions)
);

COMMENT ON TABLE gata_run_garbled_words IS
    'Words of a run''s garbled texts: text fields where at least gata.garble-report.min-share of the words (letters only, 3 letters or more, no capital) fail the word test after every repair. Each word with the spelling dictionary''s suggestions. A report for choosing documents to parse with OCR and for judging suggestions; no text is changed from it. Replaced on every attempt of step 400; see GarbleReport.';
COMMENT ON COLUMN gata_run_garbled_words.ingestion_run_id IS
    'Run whose structured document holds the word.';
COMMENT ON COLUMN gata_run_garbled_words.word IS
    'The word as printed in the repaired text.';
COMMENT ON COLUMN gata_run_garbled_words.occurrences IS
    'Times the word appears in the run''s garbled texts.';
COMMENT ON COLUMN gata_run_garbled_words.element_indexes IS
    'MinerU elements holding it, ascending. A section title has no element and adds none.';
COMMENT ON COLUMN gata_run_garbled_words.suggestions IS
    'The dictionary''s suggestions, best first, at most gata.garble-report.max-suggestions; computed within gata.garble-report.time-limit, so possibly partial. Empty when there are none or the word was not asked about.';
COMMENT ON COLUMN gata_run_garbled_words.in_document IS
    'The suggestions that occur as words of the document''s readable texts: the likeliest right ones. A subset of suggestions.';
COMMENT ON COLUMN gata_run_garbled_words.suggested IS
    'Whether suggestions were asked for: false for words past gata.garble-report.max-words, the most frequent being asked first.';
COMMENT ON COLUMN gata_run_garbled_words.created IS
    'When step 400 wrote the row.';
