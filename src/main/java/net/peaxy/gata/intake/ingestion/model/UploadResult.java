package net.peaxy.gata.intake.ingestion.model;

import java.util.UUID;

/** Response of POST /projects/{projectId}/documents. */
public record UploadResult(UploadAction action, UUID documentId, UUID versionId, int versionNo,
                           UUID runId, int runNo, String sha256, int currentStep, StepStatus stepStatus) {
}
