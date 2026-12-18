-- GATA schema 8/10: chunks and everything written around them. Step 400 writes chunks, sections,
-- references, and split-word forms; step 500 context lines; step 600 hypothetical questions; step 700
-- vectors and the run's embedding record. Searches see the rows of active runs only (active).

-- ---------------------------------------------------------------------------
-- Chunks
-- ---------------------------------------------------------------------------

CREATE TABLE gata_chunks (
    id               UUID PRIMARY KEY DEFAULT uuidv7(),
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    project_id       UUID NOT NULL,
    document_id      UUID NOT NULL,
    ordinal          INTEGER NOT NULL,
    kind             VARCHAR(20) NOT NULL,
    section_no       INTEGER NOT NULL,
    section_path     TEXT NOT NULL DEFAULT '',
    header           TEXT NOT NULL DEFAULT '',
    text             TEXT NOT NULL,
    token_count      INTEGER NOT NULL,
    tokenizer_sha256 CHAR(64) NOT NULL,
    first_page_idx   INTEGER NOT NULL,
    last_page_idx    INTEGER NOT NULL,
    page_labels      TEXT[] NOT NULL DEFAULT '{}',
    element_indexes  INTEGER[] NOT NULL DEFAULT '{}',
    table_id         UUID
                     REFERENCES gata_tables (id) ON DELETE SET NULL,
    embed_sha256     CHAR(64) NOT NULL,
    chunker_version  VARCHAR(20) NOT NULL,
    active           BOOLEAN NOT NULL DEFAULT false,
    tsv              TSVECTOR GENERATED ALWAYS AS (to_tsvector('english', gata_chunk_embed_text(header, text))) STORED,
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_chunks_ordinal_uk UNIQUE (ingestion_run_id, ordinal),
    CONSTRAINT gata_chunks_ordinal_ck CHECK (ordinal > 0),
    CONSTRAINT gata_chunks_kind_ck
        CHECK (kind IN ('TEXT', 'TABLE_DESCRIPTION', 'TABLE_ROWS', 'DRAWING', 'FIGURE')),
    CONSTRAINT gata_chunks_section_ck CHECK (section_no >= 0),
    CONSTRAINT gata_chunks_text_ck CHECK (btrim(text) <> ''),
    CONSTRAINT gata_chunks_tokens_ck CHECK (token_count > 0),
    CONSTRAINT gata_chunks_tokenizer_ck CHECK (tokenizer_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT gata_chunks_pages_ck CHECK (first_page_idx >= 0 AND last_page_idx >= first_page_idx),
    CONSTRAINT gata_chunks_embed_sha_ck
        CHECK (embed_sha256 = encode(sha256(convert_to(gata_chunk_embed_text(header, text), 'UTF8')), 'hex'))
);

-- Step 700 looks up an earlier vector of the same document by the text it embedded.
CREATE INDEX gata_chunks_reuse_ix
    ON gata_chunks (document_id, embed_sha256);

-- Keyword search covers what searches see: the active runs.
CREATE INDEX gata_chunks_tsv_ix
    ON gata_chunks USING gin (tsv)
    WHERE active;

-- Part numbers and codes ("MS51957-28") that the English parser splits apart.
CREATE INDEX gata_chunks_trgm_ix
    ON gata_chunks USING gin (text gin_trgm_ops)
    WHERE active;

CREATE FUNCTION gata_chunks_fill() RETURNS trigger
LANGUAGE plpgsql AS $fn$
BEGIN
    SELECT d.project_id, d.id, coalesce(d.active_run_id = NEW.ingestion_run_id AND d.status = 'ACTIVE', false)
    INTO NEW.project_id, NEW.document_id, NEW.active
    FROM gata_ingestion_runs r
    JOIN gata_document_versions v ON v.id = r.version_id
    JOIN gata_documents d ON d.id = v.document_id
    WHERE r.id = NEW.ingestion_run_id;
    RETURN NEW;
END;
$fn$;

COMMENT ON FUNCTION gata_chunks_fill() IS
    'Trigger function that sets a new chunk''s project_id, document_id, and active from its run, so they cannot disagree with the run whatever the inserting code passes. A chunk written for the active run of an ACTIVE document (a refresh of it) is active at once; one written for a retired document is not.';

CREATE TRIGGER gata_chunks_fill
    BEFORE INSERT ON gata_chunks
    FOR EACH ROW EXECUTE FUNCTION gata_chunks_fill();

COMMENT ON TABLE gata_chunks IS
    'Retrieval chunks written by step 400, one row per chunk, in document order. Every attempt of step 400 replaces the run''s chunks. Holds no model output: text, location, token count, and a full-text vector. Vectors are in gata_chunk_embeddings.';
COMMENT ON COLUMN gata_chunks.id IS
    'Chunk id (UUIDv7).';
COMMENT ON COLUMN gata_chunks.ingestion_run_id IS
    'Run that wrote the chunk.';
COMMENT ON COLUMN gata_chunks.project_id IS
    'Project of the run''s document, set by trigger, so searches filter by project without joins.';
COMMENT ON COLUMN gata_chunks.document_id IS
    'Document of the run, set by trigger.';
COMMENT ON COLUMN gata_chunks.ordinal IS
    'Position in the document, from 1. Neighbours of a hit are ordinal - 1 and ordinal + 1 in the same run.';
COMMENT ON COLUMN gata_chunks.kind IS
    'TEXT (packed prose, lists, admonitions, inline tables, layout text, code, equations), TABLE_DESCRIPTION and TABLE_ROWS (from TableRowSerializer), DRAWING (from DrawingTableSerializer), or FIGURE (a figure''s caption with its step 300 description).';
COMMENT ON COLUMN gata_chunks.section_no IS
    'Position of the chunk''s section in StructuredDocument.sections() (depth first, root 0). Chunks of one section share it, so a hit can be expanded to its section.';
COMMENT ON COLUMN gata_chunks.section_path IS
    'Section breadcrumb, for example CHAPTER 6 CORRECTIVE MAINTENANCE > 6-4 GENERAL PROCEDURES; empty for content before the first heading.';
COMMENT ON COLUMN gata_chunks.header IS
    'Document line and breadcrumb embedded with the text (only the document line for table and drawing chunks, which name their own location, and for an uploaded image, whose document line is its file name). Stored apart, so results can show the text alone.';
COMMENT ON COLUMN gata_chunks.text IS
    'The chunk''s content.';
COMMENT ON COLUMN gata_chunks.token_count IS
    'Tokens of gata_chunk_embed_text(header, text) by the tokenizer in tokenizer_sha256, without the model''s special tokens.';
COMMENT ON COLUMN gata_chunks.tokenizer_sha256 IS
    'SHA-256 of the tokenizer.json that counted token_count. A space with another tokenizer must count again before it can rely on token_count.';
COMMENT ON COLUMN gata_chunks.first_page_idx IS
    'First page of the chunk, 0-based; 0 for an uploaded image, which has no pages.';
COMMENT ON COLUMN gata_chunks.last_page_idx IS
    'Last page of the chunk, 0-based; 0 for an uploaded image, which has no pages.';
COMMENT ON COLUMN gata_chunks.page_labels IS
    'Printed labels of the chunk''s pages, for example {6-11,6-12}.';
COMMENT ON COLUMN gata_chunks.element_indexes IS
    'MinerU content-list elements the chunk came from; {0} for the chunk of an uploaded image, which step 300 describes as element 0.';
COMMENT ON COLUMN gata_chunks.table_id IS
    'gata_tables row of a table or drawing chunk; NULL for other chunks.';
COMMENT ON COLUMN gata_chunks.embed_sha256 IS
    'SHA-256 of gata_chunk_embed_text(header, text), checked by a constraint. Step 700 reuses an earlier vector of the same document with the same hash instead of calling the model.';
COMMENT ON COLUMN gata_chunks.chunker_version IS
    'Version of the chunker''s packing rules that wrote the chunk.';
COMMENT ON COLUMN gata_chunks.active IS
    'True when the run is its document''s active run (gata_documents.active_run_id) and the document is ACTIVE. Maintained by triggers; searches and their indexes cover active chunks only.';
COMMENT ON COLUMN gata_chunks.tsv IS
    'English full-text vector of header and text, for keyword search.';
COMMENT ON COLUMN gata_chunks.created IS
    'When the chunk was written.';

-- ---------------------------------------------------------------------------
-- Sections, references, and hyphenated word forms (step 400)
-- ---------------------------------------------------------------------------

CREATE TABLE gata_sections (
    ingestion_run_id      UUID NOT NULL
                          REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    section_no            INTEGER NOT NULL,
    parent_no             INTEGER,
    kind                  VARCHAR(12) NOT NULL,
    number                TEXT,
    title                 TEXT NOT NULL,
    heading               TEXT NOT NULL,
    section_path          TEXT NOT NULL,
    depth                 INTEGER NOT NULL,
    synthetic             BOOLEAN NOT NULL,
    chunks                INTEGER NOT NULL,
    first_ordinal         INTEGER,
    last_ordinal          INTEGER,
    subtree_first_ordinal INTEGER,
    subtree_last_ordinal  INTEGER,
    first_page_idx        INTEGER,
    last_page_idx         INTEGER,
    CONSTRAINT gata_sections_pk PRIMARY KEY (ingestion_run_id, section_no),
    CONSTRAINT gata_sections_parent_fk FOREIGN KEY (ingestion_run_id, parent_no)
        REFERENCES gata_sections (ingestion_run_id, section_no) ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT gata_sections_root_ck CHECK ((section_no = 0) = (parent_no IS NULL)),
    CONSTRAINT gata_sections_order_ck CHECK (parent_no IS NULL OR parent_no < section_no),
    CONSTRAINT gata_sections_kind_ck
        CHECK (kind IN ('ROOT', 'CHAPTER', 'APPENDIX', 'SECTION', 'NUMBERED', 'TITLED', 'NAVIGATION')),
    CONSTRAINT gata_sections_chunks_ck CHECK (
        chunks >= 0
        AND (chunks = 0) = (first_ordinal IS NULL)
        AND (first_ordinal IS NULL) = (last_ordinal IS NULL)
        AND (first_ordinal IS NULL OR first_ordinal <= last_ordinal)),
    CONSTRAINT gata_sections_subtree_ck CHECK (
        (subtree_first_ordinal IS NULL) = (subtree_last_ordinal IS NULL)
        AND (subtree_first_ordinal IS NULL OR subtree_first_ordinal <= subtree_last_ordinal)
        AND (first_ordinal IS NULL OR (subtree_first_ordinal <= first_ordinal AND last_ordinal <= subtree_last_ordinal))),
    CONSTRAINT gata_sections_pages_ck CHECK (
        (first_page_idx IS NULL) = (last_page_idx IS NULL)
        AND (first_page_idx IS NULL OR first_page_idx <= last_page_idx))
);

COMMENT ON TABLE gata_sections IS
    'Sections of a run''s structured document, one row per StructuredDocument.sections() entry, numbered as gata_chunks.section_no. Rewritten by every attempt of step 400. A section''s subtree (itself and its descendants) is one run of chunk ordinals, subtree_first_ordinal to subtree_last_ordinal.';
COMMENT ON COLUMN gata_sections.ingestion_run_id IS
    'Run the section belongs to; its chunks have the same run.';
COMMENT ON COLUMN gata_sections.section_no IS
    'Position in the depth-first section list, root 0; gata_chunks.section_no points here.';
COMMENT ON COLUMN gata_sections.parent_no IS
    'Enclosing section; NULL for the root. Always lower than section_no.';
COMMENT ON COLUMN gata_sections.kind IS
    'What opened the section: ROOT, CHAPTER, APPENDIX, SECTION, NUMBERED, TITLED, NAVIGATION (contents pages).';
COMMENT ON COLUMN gata_sections.number IS
    'The printed number ("6-4.3", "K", "II"); NULL for unnumbered sections.';
COMMENT ON COLUMN gata_sections.title IS
    'Heading text without the number; chapter and appendix titles include their label.';
COMMENT ON COLUMN gata_sections.heading IS
    'The heading as a reader quotes it ("6-4.3 Platform Maintenance Extension"); empty for the root.';
COMMENT ON COLUMN gata_sections.section_path IS
    'Breadcrumb of headings from the top, as gata_chunks.section_path; empty for the root.';
COMMENT ON COLUMN gata_sections.depth IS
    '0 for the root, 1 for chapters and appendices, deeper below.';
COMMENT ON COLUMN gata_sections.synthetic IS
    'Opened from a change of page label because the heading itself was not in the text.';
COMMENT ON COLUMN gata_sections.chunks IS
    'Chunks with this section_no. 0 for a section without content of its own, and for a small leaf joined with its siblings, whose text is in the parent''s chunks under its own heading.';
COMMENT ON COLUMN gata_sections.first_ordinal IS
    'First chunk with this section_no; NULL when chunks is 0.';
COMMENT ON COLUMN gata_sections.last_ordinal IS
    'Last chunk with this section_no; NULL when chunks is 0.';
COMMENT ON COLUMN gata_sections.subtree_first_ordinal IS
    'First chunk of the section and its descendants; NULL when none of them has chunks.';
COMMENT ON COLUMN gata_sections.subtree_last_ordinal IS
    'Last chunk of the section and its descendants; NULL when none of them has chunks.';
COMMENT ON COLUMN gata_sections.first_page_idx IS
    '0-based first page of the content of the section and its descendants; NULL without content.';
COMMENT ON COLUMN gata_sections.last_page_idx IS
    '0-based last page of the content of the section and its descendants; NULL without content.';

CREATE TABLE gata_chunk_references (
    chunk_id             UUID NOT NULL
                         REFERENCES gata_chunks (id) ON DELETE CASCADE,
    kind                 VARCHAR(10) NOT NULL,
    label                TEXT NOT NULL,
    target_section_no    INTEGER,
    target_element_index INTEGER,
    CONSTRAINT gata_chunk_references_pk PRIMARY KEY (chunk_id, kind, label),
    CONSTRAINT gata_chunk_references_kind_ck CHECK (kind IN ('SECTION', 'TABLE', 'FIGURE', 'DOCUMENT')),
    CONSTRAINT gata_chunk_references_label_ck CHECK (btrim(label) <> ''),
    CONSTRAINT gata_chunk_references_section_ck CHECK (kind <> 'DOCUMENT' OR target_section_no IS NULL),
    CONSTRAINT gata_chunk_references_element_ck
        CHECK (target_element_index IS NULL OR (kind IN ('TABLE', 'FIGURE') AND target_section_no IS NOT NULL))
);

-- Incoming references: which chunks name a document, table, or section.
CREATE INDEX gata_chunk_references_label_ix
    ON gata_chunk_references (kind, upper(label));

COMMENT ON TABLE gata_chunk_references IS
    'References in a chunk''s text ("paragraph 6-4.2", "Table 7-8", "Figure FO-45, Sheet 3", "SG818-SZ-MMM-040"), each once per chunk. Sections, tables, and figures resolve within the chunk''s document when step 400 writes them; documents resolve at read time in gata_chunk_reference_targets. Deleted with the chunk.';
COMMENT ON COLUMN gata_chunk_references.chunk_id IS
    'Chunk whose text holds the reference.';
COMMENT ON COLUMN gata_chunk_references.kind IS
    'SECTION (a section number), TABLE, FIGURE (by caption label), or DOCUMENT (an identifier shaped like the document''s own printed id).';
COMMENT ON COLUMN gata_chunk_references.label IS
    'As stored for lookup: "6-4.2", "Table 7-8", "Figure 6-2 Sheet 3", "SG818-SZ-MMM-040".';
COMMENT ON COLUMN gata_chunk_references.target_section_no IS
    'Section of the chunk''s own document the reference resolves to (gata_chunks.section_no of the same run). NULL when unresolved, for example a paragraph of another volume, and always for DOCUMENT.';
COMMENT ON COLUMN gata_chunk_references.target_element_index IS
    'First MinerU element of the referenced table or figure, for its chunks (gata_chunks.element_indexes, gata_tables). NULL for sections and documents.';

CREATE TABLE gata_run_split_words (
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    form_key         TEXT NOT NULL,
    form             TEXT NOT NULL,
    joined           TEXT NOT NULL,
    decision         VARCHAR(10) NOT NULL,
    rule             VARCHAR(30) NOT NULL,
    occurrences      INTEGER NOT NULL,
    joined_count     INTEGER NOT NULL,
    element_indexes  INTEGER[] NOT NULL DEFAULT '{}',
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_run_split_words_pk PRIMARY KEY (ingestion_run_id, form_key),
    CONSTRAINT gata_run_split_words_decision_ck CHECK (decision IN ('JOIN', 'KEEP', 'UNDECIDED')),
    CONSTRAINT gata_run_split_words_rule_ck
        CHECK (rule IN ('VOCABULARY', 'HYPHENATED_MORE_COMMON', 'RECURRING_COMPOUND', 'PREFIX', 'UNSEEN', 'DECIDED')),
    CONSTRAINT gata_run_split_words_counts_ck CHECK (occurrences > 0 AND joined_count >= 0)
);

-- Looking a form up across a project's runs (review, and decisions shared by documents).
CREATE INDEX gata_run_split_words_form_ix
    ON gata_run_split_words (form_key);

COMMENT ON TABLE gata_run_split_words IS
    'Hyphenated word forms in a run''s document ("STA-TOR") and what step 400 did with each: JOIN (a word broken at a line end, hyphen removed), KEEP, or UNDECIDED (left as printed). Decided per form from the document''s own vocabulary; see TextRepair.';
COMMENT ON COLUMN gata_run_split_words.ingestion_run_id IS
    'Run whose structured document holds the form.';
COMMENT ON COLUMN gata_run_split_words.form_key IS
    'The form in lower case without a space after the hyphen ("sta-tor"); occurrences differing only in those count as one form.';
COMMENT ON COLUMN gata_run_split_words.form IS
    'The form as first printed, with the hyphen ("STA-TOR").';
COMMENT ON COLUMN gata_run_split_words.joined IS
    'The form without the hyphen, in the first occurrence''s case ("STATOR"): the text a JOIN puts in its place.';
COMMENT ON COLUMN gata_run_split_words.decision IS
    'JOIN: every occurrence replaced by joined in chunk text. KEEP: a hyphenated word of the document. UNDECIDED: left as printed because the document alone cannot tell.';
COMMENT ON COLUMN gata_run_split_words.rule IS
    'Why: VOCABULARY (joined word appears at least as often; JOIN), HYPHENATED_MORE_COMMON (KEEP), RECURRING_COMPOUND (joined never appears, form recurs; KEEP), PREFIX (first part is a prefix such as re- or pre-; UNDECIDED), UNSEEN (UNDECIDED), DECIDED (the project''s decision in gata_split_word_decisions; JOIN or KEEP).';
COMMENT ON COLUMN gata_run_split_words.occurrences IS
    'Times the form appears in repaired text: prose, admonitions, lists, captions, footnotes, figure text, contents entries, section titles. Not table cells, code, or equations.';
COMMENT ON COLUMN gata_run_split_words.joined_count IS
    'Times the joined word appears as a word anywhere in the document, table cells included: the evidence for JOIN.';
COMMENT ON COLUMN gata_run_split_words.element_indexes IS
    'MinerU element indexes whose text holds the form, ascending. A section title has no element and adds none.';
COMMENT ON COLUMN gata_run_split_words.created IS
    'When step 400 wrote the row.';

CREATE TABLE gata_split_word_decisions (
    project_id     UUID NOT NULL
                   REFERENCES gata_projects (id) ON DELETE CASCADE,
    form_key       TEXT NOT NULL,
    form           TEXT NOT NULL,
    joined         TEXT NOT NULL,
    decision       VARCHAR(10) NOT NULL,
    source         VARCHAR(10) NOT NULL,
    model          VARCHAR(200),
    prompt_version VARCHAR(64),
    decided_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_split_word_decisions_pk PRIMARY KEY (project_id, form_key),
    CONSTRAINT gata_split_word_decisions_decision_ck CHECK (decision IN ('JOIN', 'KEEP')),
    CONSTRAINT gata_split_word_decisions_source_ck CHECK (source IN ('MODEL', 'REVIEWER')),
    CONSTRAINT gata_split_word_decisions_model_ck
        CHECK ((source = 'MODEL') = (model IS NOT NULL AND prompt_version IS NOT NULL))
);

COMMENT ON TABLE gata_split_word_decisions IS
    'Decisions on hyphenated word forms ("hydrau-lic") for every document of a project: JOIN (a word broken at a line end) or KEEP. Made by the chat model for forms TextRepair left UNDECIDED, or by a reviewer for any form. Step 400 applies them ahead of its own rules.';
COMMENT ON COLUMN gata_split_word_decisions.project_id IS
    'Project whose documents the decision applies to.';
COMMENT ON COLUMN gata_split_word_decisions.form_key IS
    'The form in lower case without a space after the hyphen, as in gata_run_split_words.form_key.';
COMMENT ON COLUMN gata_split_word_decisions.form IS
    'The form as printed, for display.';
COMMENT ON COLUMN gata_split_word_decisions.joined IS
    'The form without the hyphen, for display.';
COMMENT ON COLUMN gata_split_word_decisions.decision IS
    'JOIN: remove the hyphen wherever the form occurs. KEEP: leave the form as printed.';
COMMENT ON COLUMN gata_split_word_decisions.source IS
    'MODEL: the chat model answered for the form. REVIEWER: set through the API; never replaced by a model answer.';
COMMENT ON COLUMN gata_split_word_decisions.model IS
    'Chat model that decided; NULL for a reviewer.';
COMMENT ON COLUMN gata_split_word_decisions.prompt_version IS
    'Fingerprint of the prompt and schema the model was asked with (SplitWordPrompt.VERSION); NULL for a reviewer.';
COMMENT ON COLUMN gata_split_word_decisions.decided_at IS
    'When the decision was made or last changed.';

-- ---------------------------------------------------------------------------
-- Context lines (step 500)
-- ---------------------------------------------------------------------------

CREATE TABLE gata_chunk_contexts (
    chunk_id         UUID PRIMARY KEY
                     REFERENCES gata_chunks (id) ON DELETE CASCADE,
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    base_header      TEXT NOT NULL,
    base_sha256      CHAR(64) NOT NULL,
    status           VARCHAR(10) NOT NULL,
    context          TEXT,
    model            VARCHAR(200) NOT NULL,
    prompt_version   VARCHAR(64) NOT NULL,
    error            TEXT,
    reused_from      UUID,
    duration_ms      BIGINT NOT NULL DEFAULT 0,
    output_tokens    INTEGER,
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_chunk_contexts_status_ck CHECK (status IN ('DONE', 'FAILED')),
    CONSTRAINT gata_chunk_contexts_context_ck
        CHECK ((status = 'DONE') = (context IS NOT NULL AND btrim(context) <> '')),
    CONSTRAINT gata_chunk_contexts_error_ck CHECK ((status = 'FAILED') = (error IS NOT NULL)),
    CONSTRAINT gata_chunk_contexts_sha_ck CHECK (base_sha256 ~ '^[0-9a-f]{64}$')
);

-- Reuse: a line of an earlier chunk with the same base header and text.
CREATE INDEX gata_chunk_contexts_base_ix
    ON gata_chunk_contexts (base_sha256);
CREATE INDEX gata_chunk_contexts_run_ix
    ON gata_chunk_contexts (ingestion_run_id);

COMMENT ON TABLE gata_chunk_contexts IS
    'Context lines of step 500: one model-written sentence per selected chunk ("Steps 8 to 14 of removing the PME hinge assembly"). A DONE line is the last row of the chunk''s header, so it is embedded and keyword-indexed with the chunk. Deleted with the chunk; step 500 removes a line by restoring base_header.';
COMMENT ON COLUMN gata_chunk_contexts.chunk_id IS
    'Chunk the line belongs to.';
COMMENT ON COLUMN gata_chunk_contexts.ingestion_run_id IS
    'Run of the chunk.';
COMMENT ON COLUMN gata_chunk_contexts.base_header IS
    'The chunk''s header as step 400 wrote it, without the line: what the header goes back to when the line is removed or fails.';
COMMENT ON COLUMN gata_chunk_contexts.base_sha256 IS
    'SHA-256 of base_header and text as embedded (gata_chunk_embed_text). A later run''s chunk with the same value gets a copy of the line instead of a model call.';
COMMENT ON COLUMN gata_chunk_contexts.status IS
    'DONE: the line is in the header. FAILED: the answer was unusable or too long; the header is base_header, and the next execution of step 500 tries again.';
COMMENT ON COLUMN gata_chunk_contexts.context IS
    'The line; NULL when FAILED.';
COMMENT ON COLUMN gata_chunk_contexts.model IS
    'Chat model that wrote the line (or the copied one).';
COMMENT ON COLUMN gata_chunk_contexts.prompt_version IS
    'Fingerprint of the prompt and schema (ContextPrompt.VERSION); a STALE refresh redoes lines of another version.';
COMMENT ON COLUMN gata_chunk_contexts.error IS
    'Why a FAILED line failed.';
COMMENT ON COLUMN gata_chunk_contexts.reused_from IS
    'Chunk of an earlier run whose line was copied; NULL when the model was called. No foreign key: the earlier run may be deleted.';
COMMENT ON COLUMN gata_chunk_contexts.duration_ms IS
    'Time in the model call, a retry included; 0 for a copy.';
COMMENT ON COLUMN gata_chunk_contexts.output_tokens IS
    'Tokens the model generated, reasoning included, when the server reported them.';
COMMENT ON COLUMN gata_chunk_contexts.created IS
    'When the line was written; an ALL refresh redoes lines written before it was requested.';

-- ---------------------------------------------------------------------------
-- Hypothetical questions (step 600)
-- ---------------------------------------------------------------------------

CREATE TABLE gata_chunk_question_sets (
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
    prompt_version      VARCHAR(64) NOT NULL,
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

-- Step 600 reads and changes a run's sets together.
CREATE INDEX gata_chunk_question_sets_run_ix
    ON gata_chunk_question_sets (ingestion_run_id);

COMMENT ON TABLE gata_chunk_question_sets IS
    'What step 600 did for one chunk: the questions it was asked for, the audience, model, and prompt that wrote them, and their cost, or why the answer could not be used. Deleted with its chunk. The questions are in gata_chunk_questions.';
COMMENT ON COLUMN gata_chunk_question_sets.chunk_id IS
    'Chunk the questions were written for.';
COMMENT ON COLUMN gata_chunk_question_sets.ingestion_run_id IS
    'Run of the chunk, copied so step 600 finds a run''s sets without a join.';
COMMENT ON COLUMN gata_chunk_question_sets.status IS
    'DONE: questions stored. FAILED: the model''s answer could not be used (cut off twice, invalid JSON, no usable question); the chunk is still found by its content, and the next step 600 attempt tries again.';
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

CREATE TABLE gata_chunk_questions (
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

-- Step 700 reuses an earlier vector of the same question text.
CREATE INDEX gata_chunk_questions_sha_ix
    ON gata_chunk_questions (question_sha256);

COMMENT ON TABLE gata_chunk_questions IS
    'Hypothetical questions written by step 600, most likely first. Step 700 embeds each as a QUESTION vector of its chunk with variant_no = question_no; a release carrying N questions per chunk carries question_no <= N.';
COMMENT ON COLUMN gata_chunk_questions.chunk_id IS
    'Chunk (and question set) the question belongs to.';
COMMENT ON COLUMN gata_chunk_questions.question_no IS
    'Position in the model''s answer after cleaning, from 1; the most likely question is 1.';
COMMENT ON COLUMN gata_chunk_questions.question IS
    'The question, cleaned: whitespace collapsed, list markers removed.';
COMMENT ON COLUMN gata_chunk_questions.question_sha256 IS
    'SHA-256 of question, checked by a constraint. Step 700 copies an earlier vector of the same text instead of calling the model.';

-- ---------------------------------------------------------------------------
-- Vectors and the embedding record per run (step 700)
-- ---------------------------------------------------------------------------

CREATE TABLE gata_chunk_embeddings (
    space_id   SMALLINT NOT NULL
               REFERENCES gata_embedding_spaces (id) ON DELETE CASCADE,
    chunk_id   UUID NOT NULL
               REFERENCES gata_chunks (id) ON DELETE CASCADE,
    variant    VARCHAR(10) NOT NULL DEFAULT 'CONTENT',
    variant_no SMALLINT NOT NULL DEFAULT 0,
    project_id UUID NOT NULL,
    active     BOOLEAN NOT NULL DEFAULT false,
    embedding  vector NOT NULL,
    created    TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (space_id, chunk_id, variant, variant_no),
    CONSTRAINT gata_chunk_embeddings_variant_ck
        CHECK ((variant = 'CONTENT' AND variant_no = 0) OR (variant = 'QUESTION' AND variant_no > 0))
);

-- Deleting a run's chunks cascades here; without this index every cascade scans the table.
CREATE INDEX gata_chunk_embeddings_chunk_ix
    ON gata_chunk_embeddings (chunk_id);

CREATE FUNCTION gata_chunk_embeddings_fill() RETURNS trigger
LANGUAGE plpgsql AS $fn$
BEGIN
    SELECT c.project_id, c.active
    INTO NEW.project_id, NEW.active
    FROM gata_chunks c
    WHERE c.id = NEW.chunk_id;
    RETURN NEW;
END;
$fn$;

COMMENT ON FUNCTION gata_chunk_embeddings_fill() IS
    'Trigger function that copies project_id and active from the vector''s chunk, so the HNSW index can filter by them without a join and they cannot disagree with the chunk.';

CREATE TRIGGER gata_chunk_embeddings_fill
    BEFORE INSERT ON gata_chunk_embeddings
    FOR EACH ROW EXECUTE FUNCTION gata_chunk_embeddings_fill();

-- Checked on update too, so a vector cannot be replaced by one of another length.
CREATE TRIGGER gata_chunk_embeddings_dimension
    BEFORE INSERT OR UPDATE OF embedding, space_id ON gata_chunk_embeddings
    FOR EACH ROW EXECUTE FUNCTION gata_check_embedding_dimension();

COMMENT ON TABLE gata_chunk_embeddings IS
    'Vectors of chunks: one CONTENT vector per chunk and one QUESTION vector per question of gata_chunk_questions, per space. The column is untyped so every space shares the table; each space has two partial HNSW indexes, gata_chunk_embeddings_s<id>_content_hnsw and _question_hnsw (WHERE space_id = <id> AND active AND variant = ...), which cast to its dimension.';
COMMENT ON COLUMN gata_chunk_embeddings.space_id IS
    'Embedding space the vector belongs to. Vectors of different spaces are never compared.';
COMMENT ON COLUMN gata_chunk_embeddings.chunk_id IS
    'Chunk the vector represents.';
COMMENT ON COLUMN gata_chunk_embeddings.variant IS
    'CONTENT (the chunk''s own text) or QUESTION (a hypothetical question written for the chunk by step 600).';
COMMENT ON COLUMN gata_chunk_embeddings.variant_no IS
    '0 for CONTENT; 1..n for the chunk''s QUESTION vectors.';
COMMENT ON COLUMN gata_chunk_embeddings.project_id IS
    'Copied from the chunk by trigger, for filtering inside the index scan.';
COMMENT ON COLUMN gata_chunk_embeddings.active IS
    'Copied from the chunk and kept in step with it by trigger. The HNSW index holds active rows only, so earlier runs stay stored for rollback without slowing search.';
COMMENT ON COLUMN gata_chunk_embeddings.embedding IS
    'The vector, at full precision, normalized when the space is. Its length is checked against the space''s dimension on insert and update.';
COMMENT ON COLUMN gata_chunk_embeddings.created IS
    'When the vector was stored (embedded or copied from an earlier run).';

-- A question vector goes with its question: vectors reference the chunk, not the question, so a
-- foreign key cannot do this.
CREATE FUNCTION gata_chunk_questions_drop_vector() RETURNS trigger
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

CREATE TRIGGER gata_chunk_questions_drop_vector
    AFTER DELETE ON gata_chunk_questions
    FOR EACH ROW EXECUTE FUNCTION gata_chunk_questions_drop_vector();

CREATE TABLE gata_run_embeddings (
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    space_id         SMALLINT NOT NULL
                     REFERENCES gata_embedding_spaces (id) ON DELETE CASCADE,
    check_id         UUID NOT NULL
                     REFERENCES gata_embedding_checks (id) ON DELETE CASCADE,
    build_version    VARCHAR(64) NOT NULL,
    started_at       TIMESTAMPTZ NOT NULL,
    finished_at      TIMESTAMPTZ NOT NULL,
    chunks           INTEGER NOT NULL,
    vectors          INTEGER NOT NULL,
    embedded         INTEGER NOT NULL,
    reused           INTEGER NOT NULL,
    kept             INTEGER NOT NULL DEFAULT 0,
    questions        INTEGER NOT NULL DEFAULT 0,
    question_vectors INTEGER NOT NULL DEFAULT 0,
    input_tokens     BIGINT NOT NULL,
    PRIMARY KEY (ingestion_run_id, space_id),
    CONSTRAINT gata_run_embeddings_counts_ck
        CHECK (chunks >= 0 AND embedded >= 0 AND reused >= 0 AND kept >= 0 AND input_tokens >= 0
               AND vectors = embedded + reused + kept),
    CONSTRAINT gata_run_embeddings_questions_ck
        CHECK (questions >= 0 AND question_vectors >= 0 AND question_vectors <= vectors),
    CONSTRAINT gata_run_embeddings_time_ck CHECK (finished_at >= started_at)
);

COMMENT ON TABLE gata_run_embeddings IS
    'What step 700 did for a run in one embedding space: the canary check it passed, the build, and how many vectors it embedded or reused, chunk content and questions together. Rewritten by every successful attempt. A release export reads it to prove each document was embedded in the release''s space.';
COMMENT ON COLUMN gata_run_embeddings.ingestion_run_id IS
    'Run whose chunks were embedded.';
COMMENT ON COLUMN gata_run_embeddings.space_id IS
    'Space the vectors were stored in.';
COMMENT ON COLUMN gata_run_embeddings.check_id IS
    'Canary check the attempt passed before embedding, which names the server, served model, and build.';
COMMENT ON COLUMN gata_run_embeddings.build_version IS
    'GATA build that ran the attempt.';
COMMENT ON COLUMN gata_run_embeddings.started_at IS
    'When the attempt started embedding into this space.';
COMMENT ON COLUMN gata_run_embeddings.finished_at IS
    'When it finished.';
COMMENT ON COLUMN gata_run_embeddings.chunks IS
    'Chunks of the run.';
COMMENT ON COLUMN gata_run_embeddings.vectors IS
    'Vectors the run has in this space after the attempt, CONTENT and QUESTION: embedded + reused + kept.';
COMMENT ON COLUMN gata_run_embeddings.embedded IS
    'Vectors the attempt made by calling the model.';
COMMENT ON COLUMN gata_run_embeddings.reused IS
    'Vectors the attempt copied from an earlier vector of the same text: a chunk of the same document with the same embed_sha256, or any question with the same question_sha256.';
COMMENT ON COLUMN gata_run_embeddings.kept IS
    'Vectors the run already had when the attempt started: stored by an earlier attempt that stopped part way, or by an earlier run of the step that is being run again.';
COMMENT ON COLUMN gata_run_embeddings.questions IS
    'Questions of the run''s chunks (gata_chunk_questions) when the attempt finished.';
COMMENT ON COLUMN gata_run_embeddings.question_vectors IS
    'QUESTION vectors among vectors; equal to questions after a successful attempt.';
COMMENT ON COLUMN gata_run_embeddings.input_tokens IS
    'Tokens the attempt sent to the model, chunks and questions, counted by the space''s tokenizer.';

-- ---------------------------------------------------------------------------
-- Active rows follow the document's active run and status
-- ---------------------------------------------------------------------------

CREATE FUNCTION gata_documents_active_chunks() RETURNS trigger
LANGUAGE plpgsql AS $fn$
BEGIN
    UPDATE gata_chunks c
    SET active = (c.ingestion_run_id = NEW.active_run_id AND NEW.status = 'ACTIVE')
    WHERE c.document_id = NEW.id
      AND c.ingestion_run_id IN (OLD.active_run_id, NEW.active_run_id);

    UPDATE gata_chunk_embeddings e
    SET active = c.active
    FROM gata_chunks c
    WHERE e.chunk_id = c.id
      AND c.document_id = NEW.id
      AND c.ingestion_run_id IN (OLD.active_run_id, NEW.active_run_id)
      AND e.active IS DISTINCT FROM c.active;
    RETURN NULL;
END;
$fn$;

COMMENT ON FUNCTION gata_documents_active_chunks() IS
    'Trigger function that sets active on the chunks and vectors of the document''s previous and new active run, in the transaction that changes active_run_id or status: chunks are active only for the active run of an ACTIVE document. Covers a completed run, a rollback by hand, retiring, and restoring.';

CREATE TRIGGER gata_documents_active_chunks
    AFTER UPDATE OF active_run_id, status ON gata_documents
    FOR EACH ROW
    WHEN (OLD.active_run_id IS DISTINCT FROM NEW.active_run_id OR OLD.status IS DISTINCT FROM NEW.status)
    EXECUTE FUNCTION gata_documents_active_chunks();

-- ---------------------------------------------------------------------------
-- Failed model calls (steps 300, 310, 320, 500, 600)
-- ---------------------------------------------------------------------------

CREATE TABLE gata_llm_failures (
    id               UUID PRIMARY KEY DEFAULT uuidv7(),
    ingestion_run_id UUID NOT NULL
                     REFERENCES gata_ingestion_runs (id) ON DELETE CASCADE,
    step             INTEGER NOT NULL
                     REFERENCES gata_ingestion_steps (id),
    item_type        VARCHAR(20) NOT NULL,
    item_key         TEXT NOT NULL,
    item_label       TEXT NOT NULL,
    chunk_id         UUID
                     REFERENCES gata_chunks (id) ON DELETE CASCADE,
    element_index    INTEGER,
    page_idx         INTEGER,
    call_no          SMALLINT NOT NULL,
    kind             VARCHAR(20) NOT NULL,
    error            TEXT NOT NULL,
    model            VARCHAR(200) NOT NULL,
    prompt_version   VARCHAR(64) NOT NULL,
    server           VARCHAR(500) NOT NULL,
    request          JSONB NOT NULL,
    images           JSONB NOT NULL DEFAULT '{}'::jsonb,
    response         JSONB,
    duration_ms      BIGINT NOT NULL,
    created          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_llm_failures_item_type_ck CHECK (item_type IN ('CHUNK', 'IMAGE', 'TABLE', 'TABLE_PAGE')),
    CONSTRAINT gata_llm_failures_chunk_ck CHECK ((item_type = 'CHUNK') = (chunk_id IS NOT NULL)),
    CONSTRAINT gata_llm_failures_call_no_ck CHECK (call_no > 0),
    CONSTRAINT gata_llm_failures_kind_ck
        CHECK (kind IN ('TRUNCATED', 'INVALID_JSON', 'NO_USABLE_ANSWER', 'REJECTED', 'TIMED_OUT')),
    CONSTRAINT gata_llm_failures_item_call_uk UNIQUE (ingestion_run_id, step, item_key, call_no),
    CONSTRAINT gata_llm_failures_request_ck CHECK (jsonb_typeof(request) = 'object'),
    CONSTRAINT gata_llm_failures_images_ck CHECK (jsonb_typeof(images) = 'object'),
    CONSTRAINT gata_llm_failures_response_ck CHECK (response IS NULL OR jsonb_typeof(response) = 'object'),
    CONSTRAINT gata_llm_failures_duration_ck CHECK (duration_ms >= 0)
);

-- The unique constraint's index serves lookups by run and step, and by run, step and item.
CREATE INDEX gata_llm_failures_chunk_ix
    ON gata_llm_failures (chunk_id)
    WHERE chunk_id IS NOT NULL;

CREATE INDEX gata_llm_failures_analysis_ix
    ON gata_llm_failures (step, kind, model);

COMMENT ON TABLE gata_llm_failures IS
    'Model calls that failed for an item (a chunk, image, table, or table page), one row per call, with the request as sent and what came back, so anyone can send it again to the same model or another. Holds what is still failed: the step deletes an item''s rows when the item succeeds and replaces them when it fails again. Deleted with the run, and with the chunk for CHUNK items. Read through GET /api/v1/runs/{runId}/llm-failures.';
COMMENT ON COLUMN gata_llm_failures.id IS
    'Failure id (UUIDv7, so ordering by id is ordering by time).';
COMMENT ON COLUMN gata_llm_failures.ingestion_run_id IS
    'Run the item belongs to.';
COMMENT ON COLUMN gata_llm_failures.step IS
    'Step that made the call, for example 600 for questions.';
COMMENT ON COLUMN gata_llm_failures.item_type IS
    'CHUNK, IMAGE, TABLE, or TABLE_PAGE.';
COMMENT ON COLUMN gata_llm_failures.item_key IS
    'The item''s id within the run, stable across attempts and refreshes: the chunk id for CHUNK, element:<index> for IMAGE, TABLE, and TABLE_PAGE (the page''s own element).';
COMMENT ON COLUMN gata_llm_failures.item_label IS
    'The item as people find it in the document, for example chunk 42 "3.2 Hydraulic reservoir" ("Remove the four bolts...").';
COMMENT ON COLUMN gata_llm_failures.chunk_id IS
    'The chunk, for CHUNK items; NULL otherwise. Deleting the chunk (a refresh from chunking) deletes its rows.';
COMMENT ON COLUMN gata_llm_failures.element_index IS
    'Content-list element of an IMAGE or TABLE item; NULL otherwise.';
COMMENT ON COLUMN gata_llm_failures.page_idx IS
    '0-based page of the item, when it has one.';
COMMENT ON COLUMN gata_llm_failures.call_no IS
    'Which call of the item''s attempt failed: 1 for the first, 2 for the retry with another seed after a cut-off.';
COMMENT ON COLUMN gata_llm_failures.kind IS
    'TRUNCATED (cut off at max_tokens), INVALID_JSON, NO_USABLE_ANSWER (valid JSON the step could not use), REJECTED (a 4xx or an empty answer), or TIMED_OUT (GATA''s request-timeout or a gateway''s 504).';
COMMENT ON COLUMN gata_llm_failures.error IS
    'The error as the step reported it.';
COMMENT ON COLUMN gata_llm_failures.model IS
    'Model name the request was sent to (the request''s model field).';
COMMENT ON COLUMN gata_llm_failures.prompt_version IS
    'Fingerprint of the step''s prompts and schema, as stored with the item''s results.';
COMMENT ON COLUMN gata_llm_failures.server IS
    'Base URL of the server the request went to, including /v1.';
COMMENT ON COLUMN gata_llm_failures.request IS
    'The /chat/completions body exactly as sent (seed and temperature of a retry included), with each inline image replaced by a placeholder gata-image:sha256:<hex> listed in images.';
COMMENT ON COLUMN gata_llm_failures.images IS
    'The images the request''s placeholders stand for, as a JSON object: placeholder -> {"key": object key, "mimeType": ..., "bytes": size}. Empty for text calls. The API puts the images back into the request.';
COMMENT ON COLUMN gata_llm_failures.response IS
    'The first choice as returned: finishReason, promptTokens, completionTokens, and the whole content and reasoningContent. NULL when nothing came back (timeout, connection or HTTP error).';
COMMENT ON COLUMN gata_llm_failures.duration_ms IS
    'From sending the request to having the response or the error.';
COMMENT ON COLUMN gata_llm_failures.created IS
    'When the call failed.';
