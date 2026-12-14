package net.peaxy.gata.intake.ingestion.model;

import java.util.UUID;

public record RunRow(UUID id, UUID versionId, int runNo, int currentStep, StepStatus stepStatus, String objectPrefix) {

    public static final int COMPLETED_STEP = 100;

    public boolean completed() {
        return currentStep == COMPLETED_STEP && stepStatus == StepStatus.DONE;
    }

    public boolean failed() {
        return stepStatus == StepStatus.FAILED;
    }

    /** Pending, running, or done with a step and waiting to advance. */
    public boolean inProgress() {
        return !completed() && !failed();
    }
}
