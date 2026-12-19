-- GATA schema change 11: CHECK constraints on the four coded columns that had none, so every
-- column holding a coded value lists its values in the schema and CodedValueVerifier compares the
-- list with its enum at startup.
--
--   gata_images.kind         ImageKind                     (catalog: imageKind)
--   gata_images.skip_reason  ImageOutcome.SkipReason       (catalog: imageSkipReason)
--   gata_tables.kind         TableDescription.Kind         (catalog: tableKind)
--   gata_tables.skip_reason  TableRepository.SkipReason    (catalog: tableSkipReason)
--
-- Each constraint is dropped if it exists and added again, so the migration can run twice and a
-- later change of values is one more migration of the same shape. NULL passes a CHECK, so rows
-- without a kind or skip reason (not described, not skipped) are unaffected. Every value stored so
-- far came from these enums; a row with any other value stops the migration, naming the constraint.

-- ---------------------------------------------------------------------------
-- Images (step 300)
-- ---------------------------------------------------------------------------

ALTER TABLE gata_images DROP CONSTRAINT IF EXISTS gata_images_kind_ck;
ALTER TABLE gata_images ADD CONSTRAINT gata_images_kind_ck
    CHECK (kind IN ('DIAGRAM', 'SCHEMATIC', 'DRAWING', 'CHART', 'TABLE', 'PHOTO', 'SCREENSHOT', 'TEXT',
                    'ICON_OR_LOGO', 'OTHER'));

ALTER TABLE gata_images DROP CONSTRAINT IF EXISTS gata_images_skip_reason_ck;
ALTER TABLE gata_images ADD CONSTRAINT gata_images_skip_reason_ck
    CHECK (skip_reason IN ('TOO_SMALL'));

COMMENT ON COLUMN gata_images.skip_reason IS
    'Why the image was not sent to the model: TOO_SMALL (narrower or shorter than gata.enrichment.image.min-width / min-height).';

-- ---------------------------------------------------------------------------
-- Tables (step 320)
-- ---------------------------------------------------------------------------

ALTER TABLE gata_tables DROP CONSTRAINT IF EXISTS gata_tables_kind_ck;
ALTER TABLE gata_tables ADD CONSTRAINT gata_tables_kind_ck
    CHECK (kind IN ('PARTS_LIST', 'SPECIFICATION', 'SETTINGS_OR_LIMITS', 'CONTROLS_AND_INDICATORS', 'TROUBLESHOOTING',
                    'PROCEDURE', 'REFERENCE_LIST', 'CROSS_REFERENCE', 'REVISION_RECORD', 'FORM', 'OTHER'));

ALTER TABLE gata_tables DROP CONSTRAINT IF EXISTS gata_tables_skip_reason_ck;
ALTER TABLE gata_tables ADD CONSTRAINT gata_tables_skip_reason_ck
    CHECK (skip_reason IN ('NOT_A_DATA_TABLE', 'INCOMPLETE', 'NO_ROWS', 'HEADER_COLLAPSED'));
