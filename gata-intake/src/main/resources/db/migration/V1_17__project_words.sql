-- GATA schema change 17: words a project adds to the spelling dictionary.
--
-- The text repairs join broken pieces only into words the word test accepts: the en_US spelling
-- dictionary, the document's own clean words, and these. A project adds the names and terms its
-- documents use that the dictionary lacks and that are never printed cleanly in the document
-- itself ("Peterbilt", "stator"), so a letter-spaced "Pe te rb il t" can be repaired.
--
-- Words are stored in lower case, letters only, three or more: the word test compares document and
-- project words in lower case, joins only runs of letters, and lets one- and two-letter words pass
-- only from its fixed short-word list. IF NOT EXISTS lets the migration run twice.

CREATE TABLE IF NOT EXISTS gata_project_words (
    project_id UUID NOT NULL
               REFERENCES gata_projects (id) ON DELETE CASCADE,
    word       TEXT NOT NULL,
    note       TEXT,
    created    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_project_words_pk PRIMARY KEY (project_id, word),
    -- Letters only is checked by the API with Unicode's letter class; the database's character
    -- classes depend on its locale, so here only what no locale changes: case, length, no digit or space.
    CONSTRAINT gata_project_words_word_ck
        CHECK (word = lower(word) AND char_length(word) BETWEEN 3 AND 64 AND word !~ '[[:space:]0-9]'),
    CONSTRAINT gata_project_words_note_ck CHECK (note IS NULL OR char_length(note) <= 500)
);

COMMENT ON TABLE gata_project_words IS
    'Words of a project the spelling dictionary lacks, such as names and technical terms. The text repairs at step 400 accept them as words, beside the dictionary and the document''s own clean words. Added by a reviewer through PUT /projects/{projectId}/words/{word}; applied at the next run of step 400.';
COMMENT ON COLUMN gata_project_words.project_id IS
    'Project whose documents the word applies to.';
COMMENT ON COLUMN gata_project_words.word IS
    'The word in lower case: letters only, 3 to 64 of them. Matched without regard to case.';
COMMENT ON COLUMN gata_project_words.note IS
    'Why the word was added, for the next reviewer (at most 500 characters); NULL when none was given.';
COMMENT ON COLUMN gata_project_words.created IS
    'When the word was first added.';
COMMENT ON COLUMN gata_project_words.updated IS
    'When the word was last added again, which replaces its note.';
