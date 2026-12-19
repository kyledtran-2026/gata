package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * What a chunk holds (gata_chunks.kind). The same values are the {@code kind} of a chunk in a
 * release package (chunk.schema.json).
 */
@Catalogued(name = "chunkKind", description = "What a retrieval chunk holds.", columns = "gata_chunks.kind")
public enum ChunkKind implements CodedValue {

    TEXT("Text",
            "Packed prose, lists, admonitions, inline tables, layout text, code, and equations of one section."),
    TABLE_DESCRIPTION("Table description",
            "A stored table's name, purpose, summary, and column meanings: the first chunk of a large table."),
    TABLE_ROWS("Table rows",
            "Rows of a stored table, each chunk with the table's name and location."),
    DRAWING("Drawing",
            "A drawing table with its figure, and its rows or values."),
    FIGURE("Figure",
            "A figure's caption with its step 300 description and callouts, or an uploaded image's description.");

    private final String label;
    private final String description;

    ChunkKind(String label, String description) {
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
