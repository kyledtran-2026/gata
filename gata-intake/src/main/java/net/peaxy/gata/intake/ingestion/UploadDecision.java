package net.peaxy.gata.intake.ingestion;

import net.peaxy.gata.intake.ingestion.model.RunRow;
import net.peaxy.gata.intake.ingestion.model.UploadAction;
import net.peaxy.gata.intake.ingestion.model.VersionRow;

/** The re-upload rules (Phase 1 design, section 5.2), kept free of I/O so they can be unit tested. */
final class UploadDecision {

    private UploadDecision() {
    }

    /**
     * @param latestVersion highest version of the document, or null for a new document
     * @param latestRun     highest run of that version, or null
     */
    static UploadAction decide(VersionRow latestVersion, RunRow latestRun, String sha256, boolean incrementRun) {
        if (latestVersion == null) {
            return UploadAction.CREATED;
        }
        // A hash matching an older version still creates a new version: versions record upload history.
        if (!latestVersion.sha256().equals(sha256)) {
            return UploadAction.NEW_VERSION;
        }
        if (latestRun == null) {
            return UploadAction.NEW_RUN;
        }
        if (latestRun.inProgress()) {
            return UploadAction.IN_PROGRESS;
        }
        if (incrementRun) {
            return UploadAction.NEW_RUN;
        }
        return latestRun.failed() ? UploadAction.RETRIGGERED : UploadAction.EXISTING;
    }
}
