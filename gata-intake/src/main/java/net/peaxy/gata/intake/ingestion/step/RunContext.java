package net.peaxy.gata.intake.ingestion.step;

import java.net.URI;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Everything a step needs about the run it is processing.
 *
 * @param attempt        attempt number of this step, starting at 1
 * @param runPrefix      bucket-relative prefix for this run's artifacts
 * @param mineruTaskId   set if a parse task was already submitted (the step is being resumed)
 * @param leaseHeld      false once another worker has taken over the run; long steps check it and stop
 */
public record RunContext(UUID runId, String workerId, Step step, int attempt, String runPrefix,
                         UUID documentId, String documentObjectName, String originalFilename, String fileExt,
                         int versionNo, String sourceKey, long sourceSize, String sourceContentType,
                         String mineruTaskId, URI mineruBaseUrl, BooleanSupplier leaseHeld) {
}
