package local.kdt.gata.ingestion.model;

import java.util.UUID;

public record DocumentRow(UUID id, UUID projectId, String originalFilename, String fileExt,
                          String objectName, UUID activeRunId) {
}
