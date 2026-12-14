package net.peaxy.gata.intake.ingestion.model;

import java.util.UUID;

/**
 * Response of POST /projects/{projectId}/documents, and the outcome of one synced item.
 *
 * @param restored the document was RETIRED and this upload or sync made it ACTIVE again
 */
public record UploadResult(UploadAction action, UUID documentId, UUID versionId, int versionNo,
                           UUID runId, int runNo, String sha256, int currentStep, StepStatus stepStatus,
                           boolean restored) {
}
