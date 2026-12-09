-- GATA: a refresh gives the run its document type's current step list.
-- Comments only; idempotent: can be run again without errors.

COMMENT ON TABLE gata_map_ingestion_steps IS
    'Ordered list of pipeline steps for each document type. New runs copy this list, and a refreshed run (POST /runs/{id}/refresh) copies it again; other runs keep the list they copied.';
COMMENT ON COLUMN gata_ingestion_runs.steps IS
    'The run''s step list, copied from gata_map_ingestion_steps when the run was created and again when it was last refreshed, so a refresh runs steps added to the pipeline since.';
