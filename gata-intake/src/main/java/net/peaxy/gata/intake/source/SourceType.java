package net.peaxy.gata.intake.source;

/** gata_sources.type: decides which connector lists and fetches a source's items. */
public enum SourceType {
    /** Files uploaded through the API; pushed, never synced. One per project. */
    UPLOAD,
    /** Files placed in the project's area of the source inbox bucket. */
    OBJECT_STORE,
    CONFLUENCE,
    GDRIVE,
    JIRA;

    /** Whether a sync pulls the items (every type but UPLOAD). */
    public boolean pulled() {
        return this != UPLOAD;
    }
}
