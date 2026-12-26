-- GATA schema change 31: what each document covers (step document_facets, 650).
--
-- Fifteen manuals of one project compete for every question, and nothing recorded which trucks each
-- of them covers. A facet is one such fact about a whole document: MODEL 520, COMPONENT PACCAR PX-9.
-- The chat model proposes facets with the text they were read from, code checks that text, search
-- uses them at once, and a person corrects them.
--
-- The step is optional, and runs for every type with a parsing step; an uploaded image is one picture
-- with a description of its own. It stands after chunking, so a refresh that only asks for facets
-- keeps chunks, questions and vectors.
--
-- Written to run twice: tables are created if missing, constraints and comments are set again, and
-- the step is added only to lists that do not have it. Runs keep the step list they were created
-- with; a refresh copies the type's current list.

-- ------------------------------------------------------------------ the step

INSERT INTO gata_ingestion_steps (id, code, description) VALUES
    (650, 'document_facets', 'What the document covers (make, models, components, years, type), proposed by the chat model and checked against the text')
ON CONFLICT (id) DO UPDATE SET code = EXCLUDED.code, description = EXCLUDED.description;

UPDATE gata_map_ingestion_steps
SET steps          = ARRAY(SELECT s FROM unnest(steps || 650) AS u(s) ORDER BY s),
    optional_steps = ARRAY(SELECT s FROM unnest(optional_steps || 650) AS u(s) ORDER BY s)
WHERE steps && ARRAY[200, 210]
  AND NOT (650 = ANY (steps));

-- ------------------------------------------------------------------ facets

CREATE TABLE IF NOT EXISTS gata_document_facets (
    id          UUID PRIMARY KEY DEFAULT uuidv7(),
    document_id UUID NOT NULL
                REFERENCES gata_documents (id) ON DELETE CASCADE,
    facet       VARCHAR(12) NOT NULL,
    value       VARCHAR(200) NOT NULL,
    value_key   VARCHAR(200) NOT NULL,
    aliases     TEXT[] NOT NULL DEFAULT '{}',
    status      VARCHAR(10) NOT NULL DEFAULT 'PROPOSED',
    source      VARCHAR(10) NOT NULL,
    evidence    TEXT,
    created     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_document_facets_uk UNIQUE (document_id, facet, value_key),
    CONSTRAINT gata_document_facets_facet_ck
        CHECK (facet IN ('MAKE', 'MODEL', 'COMPONENT', 'YEAR', 'DOC_TYPE')),
    CONSTRAINT gata_document_facets_status_ck CHECK (status IN ('PROPOSED', 'CONFIRMED', 'REJECTED')),
    CONSTRAINT gata_document_facets_source_ck CHECK (source IN ('MODEL', 'REVIEWER')),
    CONSTRAINT gata_document_facets_key_ck CHECK (value_key <> ''),
    CONSTRAINT gata_document_facets_evidence_ck CHECK ((source = 'MODEL') = (evidence IS NOT NULL)),
    CONSTRAINT gata_document_facets_proposed_ck CHECK (status <> 'PROPOSED' OR source = 'MODEL')
);

CREATE OR REPLACE TRIGGER gata_document_facets_updated
    BEFORE UPDATE ON gata_document_facets
    FOR EACH ROW EXECUTE FUNCTION gata_set_updated();

COMMENT ON TABLE gata_document_facets IS
    'What each document covers, one fact per row: a make, a model, a component, a year, a document type. Search uses PROPOSED and CONFIRMED rows to look in the right documents first. Rows belong to the document, not to a run, so a correction outlives a re-ingestion. Reviewed through /api/v1/documents/{documentId}/facets.';
COMMENT ON COLUMN gata_document_facets.id IS
    'Facet id (UUIDv7). A PROPOSED row gets a new one each time the document is asked about.';
COMMENT ON COLUMN gata_document_facets.document_id IS
    'The document.';
COMMENT ON COLUMN gata_document_facets.facet IS
    'MAKE (manufacturer), MODEL, COMPONENT (a named product, such as PACCAR PX-9), YEAR (model year or edition), or DOC_TYPE (such as Operator''s Manual).';
COMMENT ON COLUMN gata_document_facets.value IS
    'The value as shown. A model is stored without the word "model" and without its make: 520.';
COMMENT ON COLUMN gata_document_facets.value_key IS
    'The value in lower case, letters and digits only, with no space between a letter and a digit (FacetText.key): "PX-9" and "PX 9" are one facet, so a rejected value is not proposed again under another spelling.';
COMMENT ON COLUMN gata_document_facets.aliases IS
    'Other ways people write the value: PX9 and PX 9 for PX-9. Made from the value by code, or given by a reviewer.';
COMMENT ON COLUMN gata_document_facets.status IS
    'PROPOSED: the model''s, used by search, replaced when the document is asked about again. CONFIRMED: checked or added by a person, used by search, never replaced. REJECTED: wrong, not used by search, not proposed again.';
COMMENT ON COLUMN gata_document_facets.source IS
    'MODEL: the chat model''s value, whatever its status. REVIEWER: a person''s value.';
COMMENT ON COLUMN gata_document_facets.evidence IS
    'The document''s words the model read the value from, found in the text it was sent. NULL exactly for a reviewer''s value.';
COMMENT ON COLUMN gata_document_facets.created IS
    'When the row was first stored.';
COMMENT ON COLUMN gata_document_facets.updated IS
    'When the row was last updated (maintained by trigger).';

-- ------------------------------------------------------------------ one row per document asked about

CREATE TABLE IF NOT EXISTS gata_document_facet_sets (
    document_id    UUID PRIMARY KEY
                   REFERENCES gata_documents (id) ON DELETE CASCADE,
    status         VARCHAR(10) NOT NULL,
    input_sha256   CHAR(64) NOT NULL,
    model          VARCHAR(200) NOT NULL,
    prompt_version VARCHAR(64) NOT NULL,
    proposed       INTEGER NOT NULL DEFAULT 0,
    refused        JSONB NOT NULL DEFAULT '[]'::jsonb,
    duration_ms    BIGINT NOT NULL,
    error          TEXT,
    created        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT gata_document_facet_sets_status_ck CHECK (status IN ('DONE', 'FAILED')),
    CONSTRAINT gata_document_facet_sets_error_ck CHECK ((status = 'FAILED') = (error IS NOT NULL)),
    CONSTRAINT gata_document_facet_sets_proposed_ck CHECK (proposed >= 0),
    CONSTRAINT gata_document_facet_sets_refused_ck CHECK (jsonb_typeof(refused) = 'array'),
    CONSTRAINT gata_document_facet_sets_duration_ck CHECK (duration_ms >= 0)
);

COMMENT ON TABLE gata_document_facet_sets IS
    'The last time step 650 asked the chat model what a document covers. A DONE row with the same input, model and prompt version is kept without a call, so a document that has no facets is not asked again either.';
COMMENT ON COLUMN gata_document_facet_sets.document_id IS
    'The document.';
COMMENT ON COLUMN gata_document_facet_sets.status IS
    'DONE: the answer is stored, even when it named nothing. FAILED: no usable answer; facets of an earlier answer stay, and the next execution asks again.';
COMMENT ON COLUMN gata_document_facet_sets.input_sha256 IS
    'SHA-256 of the text sent about the document; it changes with the document''s text, title or subject.';
COMMENT ON COLUMN gata_document_facet_sets.model IS
    'Chat model that was asked.';
COMMENT ON COLUMN gata_document_facet_sets.prompt_version IS
    'Fingerprint of prompt and schema (FacetPrompt.VERSION).';
COMMENT ON COLUMN gata_document_facet_sets.proposed IS
    'Rows the answer added; a facet a person had confirmed or rejected already is not counted.';
COMMENT ON COLUMN gata_document_facet_sets.refused IS
    'Facets the evidence check left out, as a JSON array of {facet, value, evidence, reason}: a number that is not in the quoted text, or a quote that is not in the document.';
COMMENT ON COLUMN gata_document_facet_sets.duration_ms IS
    'Time in the model calls, a retry after a cut-off included.';
COMMENT ON COLUMN gata_document_facet_sets.error IS
    'Why no answer could be used; NULL when DONE.';
COMMENT ON COLUMN gata_document_facet_sets.created IS
    'When the document was last asked about.';

-- ------------------------------------------------------------------ failed calls about a document

ALTER TABLE gata_llm_failures DROP CONSTRAINT IF EXISTS gata_llm_failures_item_type_ck;
ALTER TABLE gata_llm_failures ADD CONSTRAINT gata_llm_failures_item_type_ck
    CHECK (item_type IN ('CHUNK', 'IMAGE', 'TABLE', 'TABLE_PAGE', 'DOCUMENT'));

COMMENT ON COLUMN gata_llm_failures.item_type IS
    'CHUNK, IMAGE, TABLE, TABLE_PAGE, or DOCUMENT (step 650, one call for the whole document).';
COMMENT ON COLUMN gata_llm_failures.item_key IS
    'The item''s id within the run, stable across attempts and refreshes: the chunk id for CHUNK, element:<index> for IMAGE, TABLE, and TABLE_PAGE (the page''s own element), document for DOCUMENT.';
