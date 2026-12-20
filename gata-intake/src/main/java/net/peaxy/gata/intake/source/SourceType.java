package net.peaxy.gata.intake.source;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** gata_sources.type: decides which connector lists and fetches a source's items. */
@Catalogued(name = "sourceType", description = "Where a source's documents come from.", columns = "gata_sources.type")
public enum SourceType implements CodedValue {

    /** Files uploaded through the API; pushed, never synced. One per project. */
    UPLOAD("Upload",
            "Files uploaded through the API. Pushed, never synced; one per project."),
    /** Files placed in the project's area of the source inbox bucket. */
    OBJECT_STORE("Object store",
            "Files placed in the project's folder of the source inbox bucket."),
    CONFLUENCE("Confluence",
            "Pages and attachments of a Confluence space."),
    GDRIVE("Google Drive",
            "Files of a Google Drive folder."),
    JIRA("Jira",
            "Issues and attachments of a Jira project.");

    private final String label;
    private final String description;

    SourceType(String label, String description) {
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

    /** Whether a sync pulls the items (every type but UPLOAD). */
    public boolean pulled() {
        return this != UPLOAD;
    }
}
