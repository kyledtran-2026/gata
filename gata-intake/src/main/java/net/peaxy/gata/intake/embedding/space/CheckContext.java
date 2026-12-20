package net.peaxy.gata.intake.embedding.space;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/** Why a canary check ran; stored in gata_embedding_checks.context. */
@Catalogued(name = "checkContext", description = "Why a canary check of an embedding space ran.",
        columns = "gata_embedding_checks.context")
public enum CheckContext implements CodedValue {

    REGISTER("Registration",
            "Right after a space's canaries were stored: proves the server reproduces its own vectors."),
    STARTUP("Startup",
            "When GATA starts, against the configured embedding server."),
    EMBED_STEP("Embedding step",
            "At the start of an attempt of the embedding step (700)."),
    BACKFILL("Backfill",
            "Before a backfill embeds the vectors active chunks lack in a space."),
    MANUAL("Manual",
            "Requested through POST /api/v1/embedding-spaces/{id}/check.");

    private final String label;
    private final String description;

    CheckContext(String label, String description) {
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
