package net.peaxy.gata.core.release;

/**
 * Kind of a released chunk, as gata_chunks.kind. An enum rather than a string because GATA-CHAT
 * shows them differently (a table's rows as a table, a figure with its image), so a new kind is a
 * new format version.
 */
public enum ChunkKind {
    /** Packed prose, lists, admonitions, inline tables, layout text, code, equations. */
    TEXT,
    /** A table's name, purpose, summary, and column meanings. */
    TABLE_DESCRIPTION,
    /** Rows of a table, with its column names. */
    TABLE_ROWS,
    /** Title block, legend or parts list of a drawing. */
    DRAWING,
    /** A figure's caption with its description and callouts. */
    FIGURE
}
