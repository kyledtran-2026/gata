package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * What a table-like element of a MinerU content list is, which decides how GATA processes it
 * (gata_tables.category). Each category has its own path, so they are told apart before any model
 * call.
 */
@Catalogued(name = "tableCategory", description = "What a table-like element is, which decides how GATA processes it.",
        columns = "gata_tables.category")
public enum TableCategory implements CodedValue {

    /** Described and chunked from MinerU's HTML. */
    REAL_COMPLETE("Data table", "A data table with rows from MinerU on every page."),

    /** Those pages need re-extraction (step 310). */
    REAL_INCOMPLETE("Data table, pages missing",
            "A data table with at least one page that MinerU left without rows; step 310 reads those pages."),

    /** It belongs to the drawing's figure: a parts list on a drawing is the key to its callouts. */
    DRAWING("Drawing table",
            "A title block, revision block, parts list, or legend printed on a drawing; it belongs to the drawing."),

    /** Treated as text. */
    LAYOUT("Layout box",
            "A one-row or one-column box MinerU read as a table, such as a boxed note, or a form of fields to fill in."),

    /** The whole table has to be read from the image. */
    IMAGE_TABLE("Image table", "An image that step 300 described as a table; step 310 reads the table from the image.");

    private final String label;
    private final String description;

    TableCategory(String label, String description) {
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
