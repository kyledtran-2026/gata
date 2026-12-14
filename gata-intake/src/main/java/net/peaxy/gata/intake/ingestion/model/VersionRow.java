package net.peaxy.gata.intake.ingestion.model;

import java.util.UUID;

public record VersionRow(UUID id, UUID documentId, int versionNo, String sha256, long sizeBytes,
                         String contentType, String sourceKey) {
}
