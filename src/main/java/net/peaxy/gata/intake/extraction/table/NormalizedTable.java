package net.peaxy.gata.intake.extraction.table;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A real table ready to be described, stored, and chunked: the header separated from the data,
 * header repeats and "continued" banners removed, rows split by page breaks repaired, and every
 * row traced to its page where that is known.
 *
 * @param columns      one name per column, built from the header rows that name columns ("TORQUE / IN-LB");
 *                     "Column n" when a column has no header text; unique within the table
 * @param headerRows   the header rows as printed on the first page, titles included
 * @param titles       text of the header rows that title the table instead of naming columns: a row
 *                     with one cell spanning the whole width ("Load (pounds)"), or a first row of
 *                     values that identifies what the table is about ("Rack 0 Slot 5 1756-ENBT ...")
 * @param rows         the data rows in document order
 * @param firstPageIdx page of the table's first part
 * @param lastPageIdx  page of the table's last part
 * @param removedRows  rows dropped as repeated headers, banners, or empty rows
 * @param issues       judgements a person may want to check, and problems that make the table unreliable
 */
public record NormalizedTable(List<String> columns, List<List<String>> headerRows, List<String> titles,
                              List<Row> rows, int firstPageIdx, int lastPageIdx, int removedRows,
                              List<TableIssue> issues) {

    public NormalizedTable {
        columns = List.copyOf(columns);
        headerRows = headerRows.stream().map(List::copyOf).toList();
        titles = List.copyOf(titles);
        rows = List.copyOf(rows);
        issues = List.copyOf(issues);
    }

    /** A table without titles, such as the empty grid of an image table. */
    public NormalizedTable(List<String> columns, List<List<String>> headerRows, List<Row> rows, int firstPageIdx,
                           int lastPageIdx, int removedRows, List<TableIssue> issues) {
        this(columns, headerRows, List.of(), rows, firstPageIdx, lastPageIdx, removedRows, issues);
    }

    /**
     * One data row.
     *
     * @param rowNo   1-based position among the data rows
     * @param cells   one value per column; a row from a page whose column count differs keeps its own width
     * @param pageIdx the page the row is printed on; null when MinerU merged several pages' rows into the
     *                first part, so only the table's page range is known
     */
    public record Row(int rowNo, List<String> cells, @Nullable Integer pageIdx) {
        public Row {
            cells = List.copyOf(cells);
        }
    }

    /** Something the normalizer decided or found, with the page it concerns. */
    public sealed interface TableIssue {

        int pageIdx();

        /**
         * A page has a different number of columns than the header. Its rows are kept with their own
         * width but cannot be matched to the columns, so the table is not reliable.
         */
        record ColumnMismatch(int pageIdx, int expected, int found) implements TableIssue {
        }

        /** The first row of a page was the rest of the previous page's last row and was appended to it. */
        record SplitRowJoined(int pageIdx, int rowNo) implements TableIssue {
        }

        /**
         * A row at the top of a page had an empty first column, as rows under a merged cell begun on the
         * previous page do; the value was carried down from the row above.
         */
        record GroupValueCarried(int pageIdx, int rowNo, int column) implements TableIssue {
        }

        /**
         * A header cell far longer than a column heading: MinerU fused several headings into one cell
         * ("ELEV HATCH TYPE LOCATIONLS1IN TRUNK 4THDKLS2IN TRUNK ..."), so the columns have no usable
         * names and the cells under them cannot be trusted either. The page has to be read again.
         *
         * @param column 0-based column of the cell
         * @param length characters in the cell
         */
        record CollapsedHeader(int pageIdx, int column, int length) implements TableIssue {
        }
    }

    /** False when a page's rows could not be matched to the columns, or the header is unreadable. */
    public boolean reliable() {
        return issues.stream().noneMatch(i -> i instanceof TableIssue.ColumnMismatch
                || i instanceof TableIssue.CollapsedHeader);
    }

    /** Whether MinerU fused the header into cells too long to be headings; such a table needs re-extraction. */
    public boolean headerCollapsed() {
        return issues.stream().anyMatch(i -> i instanceof TableIssue.CollapsedHeader);
    }

    /** Whether every row knows its page, which is the case unless MinerU merged pages. */
    public boolean pagesExact() {
        return rows.stream().allMatch(r -> r.pageIdx() != null);
    }
}
