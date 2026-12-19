package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.extraction.table.NormalizedTable.TableIssue;

/**
 * The {@code type} of each object in gata_tables.issues: one constant per subtype of the sealed
 * {@link TableIssue}, whose code is the subtype's simple name, as stored.
 *
 * <p>Its own enum rather than reading {@code getSimpleName()} at runtime, so the stored value is
 * declared once, with a label and description for the catalog, and renaming a Java class cannot
 * change stored data. {@link #of} is an exhaustive switch, so a new subtype does not compile until
 * it has a constant; {@code TableIssueTypeTest} checks that every code is a subtype's name.
 *
 * <p>Constant names follow Java style and differ from the codes ({@code COLUMN_MISMATCH},
 * {@code "ColumnMismatch"}). The value lives in JSON, so no column CHECK names it.
 */
@Catalogued(name = "tableIssueType",
        description = "A repair or problem found while normalizing a table (gata_tables.issues[].type).")
public enum TableIssueType implements CodedValue {

    COLUMN_MISMATCH("ColumnMismatch", "Column mismatch",
            "A page has another column count than the first page. It keeps its own width and the table is"
                    + " marked unreliable."),
    SPLIT_ROW_JOINED("SplitRowJoined", "Split row joined",
            "A row cut by a page break was joined to the row before it."),
    GROUP_VALUE_CARRIED("GroupValueCarried", "Group value carried",
            "Rows under a merged cell begun on the previous page took its value in their first column."),
    COLLAPSED_HEADER("CollapsedHeader", "Collapsed header",
            "A header cell over 120 characters: MinerU fused several headings into one cell. The table is marked"
                    + " unreliable.");

    private final String code;
    private final String label;
    private final String description;

    TableIssueType(String code, String label, String description) {
        this.code = code;
        this.label = label;
        this.description = description;
    }

    /** The type of an issue. */
    public static TableIssueType of(TableIssue issue) {
        return switch (issue) {
            case TableIssue.ColumnMismatch c -> COLUMN_MISMATCH;
            case TableIssue.SplitRowJoined s -> SPLIT_ROW_JOINED;
            case TableIssue.GroupValueCarried g -> GROUP_VALUE_CARRIED;
            case TableIssue.CollapsedHeader h -> COLLAPSED_HEADER;
        };
    }

    @Override
    public String code() {
        return code;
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
