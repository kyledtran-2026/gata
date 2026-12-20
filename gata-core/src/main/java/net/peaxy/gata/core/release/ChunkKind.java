package net.peaxy.gata.core.release;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * What a chunk holds: gata_chunks.kind, and the {@code kind} of a released chunk. An enum rather
 * than a string because GATA-CHAT shows them differently (a table's rows as a table, a figure with
 * its image), so a new kind is a new format version. In {@code gata-core} so intake and GATA-CHAT
 * share one set of values.
 */
@Catalogued(name = "chunkKind", description = "What a retrieval chunk holds.", columns = "gata_chunks.kind")
public enum ChunkKind implements CodedValue {

    /** Packed prose, lists, admonitions, inline tables, layout text, code, equations. */
    TEXT("Text",
            "Packed prose, lists, admonitions, inline tables, layout text, code, and equations of one section."),
    /** A table's name, purpose, summary, and column meanings. */
    TABLE_DESCRIPTION("Table description",
            "A stored table's name, purpose, summary, and column meanings: the first chunk of a large table."),
    /** Rows of a table, with its column names. */
    TABLE_ROWS("Table rows",
            "Rows of a stored table, each chunk with the table's name and location."),
    /** Title block, legend or parts list of a drawing. */
    DRAWING("Drawing",
            "A drawing table with its figure, and its rows or values."),
    /** A figure's caption with its description and callouts. */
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
