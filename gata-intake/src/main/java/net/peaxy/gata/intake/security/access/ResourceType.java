package net.peaxy.gata.intake.security.access;

/**
 * Kinds of resources an endpoint can name by id in its path. {@link JdbcTenantResolver} has one
 * query per kind, chosen by an exhaustive switch, so a new kind does not compile without its query.
 *
 * <p>Each kind declares the two names it goes by: a label for messages and the path segment of its
 * collection in the API. A new kind cannot be added without both.
 */
public enum ResourceType {

    CUSTOMER("Customer", "customers"),
    PROJECT("Project", "projects"),
    DOCUMENT("Document", "documents"),
    RUN("Run", "runs"),
    CHUNK("Chunk", "chunks"),
    IMAGE("Image", "images"),
    SOURCE("Source", "sources"),
    SYNC("Sync", "syncs"),
    RELEASE("Release", "releases"),
    LEARNING_SESSION("Learning session", "learning-sessions"),
    EXTRACTION_PROFILE("Extraction profile", "extraction-profiles"),
    QUESTION_PROFILE("Question profile", "question-profiles"),
    API_KEY("API key", "api-keys");

    private final String label;
    private final String collection;

    ResourceType(String label, String collection) {
        this.label = label;
        this.collection = collection;
    }

    /** The name used in "... not found", matching the resources' own 404 messages. */
    public String label() {
        return label;
    }

    /**
     * The path segment before the resource's id in the API: {@code runs} in {@code /api/v1/runs/{runId}}.
     * Controllers write their paths as literals; AccessRegistryTest checks every {@code @Access}
     * handler against this, which catches an annotation copied with the wrong type.
     */
    public String collection() {
        return collection;
    }
}
