package net.peaxy.gata.intake.ingestion.model;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

/** A document row as the ingest path reads it, under its row lock. */
public record DocumentRow(UUID id, UUID projectId, UUID sourceId, String externalId, String originalFilename,
                          String fileExt, String objectName, @Nullable UUID activeRunId,
                          @Nullable String versionToken, DocumentStatus status, @Nullable RetireReason retiredReason) {

    /** Retired by hand: only an upload or the restore API brings it back, never a sync. */
    public boolean retiredByHand() {
        return status == DocumentStatus.RETIRED && retiredReason == RetireReason.MANUAL;
    }
}
