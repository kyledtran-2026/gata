package net.peaxy.gata.intake.ingestion.model;

import java.util.UUID;

/** The project an upload goes to, with the object names that form its key prefix. */
public record ProjectRef(UUID projectId, UUID customerId, String customerObjectName, String projectObjectName) {
}
