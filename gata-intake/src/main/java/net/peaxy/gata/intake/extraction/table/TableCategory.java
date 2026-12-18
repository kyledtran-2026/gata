package net.peaxy.gata.intake.extraction.table;

/**
 * What a table-like element of a MinerU content list is, which decides how GATA processes it.
 * Each category has its own path, so they are told apart before any model call.
 */
public enum TableCategory {

    /** A data table with rows from MinerU on every page. Described and chunked from MinerU's HTML. */
    REAL_COMPLETE,

    /** A data table with at least one page that MinerU left without rows. Those pages need re-extraction. */
    REAL_INCOMPLETE,

    /**
     * Title block, revision block, parts list, or legend printed on a drawing. It belongs to the
     * drawing's figure: a parts list on a drawing is the key to its callouts.
     */
    DRAWING,

    /**
     * A one-row or one-column box MinerU read as a table, such as a boxed note, or a form of
     * numbered fields to fill in. Treated as text.
     */
    LAYOUT,

    /** An image block that step 300 described as a table. The whole table has to be read from the image. */
    IMAGE_TABLE
}
