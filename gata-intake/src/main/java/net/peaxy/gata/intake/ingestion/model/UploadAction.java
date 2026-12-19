package net.peaxy.gata.intake.ingestion.model;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** What an upload or a synced item did (Phase 1 design, section 5.2, and the source design). Not stored. */
@Catalogued(name = "uploadAction", description = "What an upload or a synced item did.")
public enum UploadAction implements CodedValue {

    CREATED("Created", "New document, version 1, run 1."),
    NEW_VERSION("New version", "Content differs from the latest version: new version, run 1."),
    NEW_RUN("New run", "Same content, incrementRun=true: new run of the latest version."),
    EXISTING("Already processed", "Same content, latest run completed: nothing done."),
    RETRIGGERED("Retriggered", "Same content, latest run failed: that run continues from its failed step."),
    IN_PROGRESS("In progress", "Same content, latest run still processing: nothing done."),
    UNCHANGED("Unchanged", "The source's version token equals the stored one: the content was not read."),
    SKIPPED("Skipped", "The document was retired by hand; a sync does not bring it back.");

    private final String label;
    private final String description;

    UploadAction(String label, String description) {
        this.label = label;
        this.description = description;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public String label() {
        return label;
    }

    @Override
    public String description() {
        return description;
    }
}
