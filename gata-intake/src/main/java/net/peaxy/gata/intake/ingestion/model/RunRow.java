package net.peaxy.gata.intake.ingestion.model;

import java.util.UUID;
import net.peaxy.gata.intake.ingestion.step.Steps;

public record RunRow(UUID id, UUID versionId, int runNo, int currentStep, StepStatus stepStatus, String objectPrefix) {

    public boolean completed() {
        return currentStep == Steps.COMPLETED && stepStatus == StepStatus.DONE;
    }

    public boolean failed() {
        return stepStatus == StepStatus.FAILED;
    }

    /** Pending, running, or done with a step and waiting to advance. */
    public boolean inProgress() {
        return !completed() && !failed();
    }
}
