package net.peaxy.gata.intake.ingestion.model;

import java.util.UUID;

public record DocumentRow(UUID id, UUID projectId, String originalFilename, String fileExt,
                          String objectName, UUID activeRunId) {
}
