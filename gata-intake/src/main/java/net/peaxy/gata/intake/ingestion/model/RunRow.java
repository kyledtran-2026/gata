package net.peaxy.gata.intake.ingestion.model;

import net.peaxy.gata.intake.ingestion.step.Step;

import java.util.UUID;

public record RunRow(UUID id, UUID versionId, int runNo, Step currentStep, StepStatus stepStatus, String objectPrefix) {

    public boolean completed() {
        return currentStep == Step.last() && stepStatus == StepStatus.DONE;
    }

    public boolean failed() {
        return stepStatus == StepStatus.FAILED;
    }

    /** Pending, running, or done with a step and waiting to advance. */
    public boolean inProgress() {
        return !completed() && !failed();
    }
}
