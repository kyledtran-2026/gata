package net.peaxy.gata.intake.security.access;

/**
 * Kinds of resources an endpoint can name by id in its path. {@link JdbcTenantResolver} has one
 * query per kind, chosen by an exhaustive switch, so a new kind does not compile without its query.
 */
public enum ResourceType {

    CUSTOMER("Customer"),
    PROJECT("Project"),
    DOCUMENT("Document"),
    RUN("Run"),
    CHUNK("Chunk"),
    IMAGE("Image"),
    SOURCE("Source"),
    SYNC("Sync"),
    RELEASE("Release"),
    EXTRACTION_PROFILE("Extraction profile"),
    QUESTION_PROFILE("Question profile"),
    API_KEY("API key");

    private final String label;

    ResourceType(String label) {
        this.label = label;
    }

    /** The name used in "... not found", matching the resources' own 404 messages. */
    public String label() {
        return label;
    }
}
