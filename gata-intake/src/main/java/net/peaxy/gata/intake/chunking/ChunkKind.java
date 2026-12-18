package net.peaxy.gata.intake.chunking;

/** What a chunk holds; stored in gata_chunks.kind. */
public enum ChunkKind {
    /** Packed prose, lists, admonitions, inline tables, layout text, code, and equations of one section. */
    TEXT,
    /** A stored table's description (TableRowSerializer's first chunk). */
    TABLE_DESCRIPTION,
    /** Rows of a stored table, each with the table's name and location. */
    TABLE_ROWS,
    /** A drawing table with its figure, and its rows or values (DrawingTableSerializer). */
    DRAWING,
    /** A figure's caption with its step 300 description and callouts. */
    FIGURE
}
