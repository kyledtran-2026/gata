package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.structure.StructureBuilder;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.extraction.table.NormalizedTable.Row;
import net.peaxy.gata.intake.extraction.table.NormalizedTable.TableIssue;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static net.peaxy.gata.intake.mineru.content.Fixtures.contentList;
import static net.peaxy.gata.intake.mineru.content.Fixtures.html;
import static net.peaxy.gata.intake.mineru.content.Fixtures.page;
import static net.peaxy.gata.intake.mineru.content.Fixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TableNormalizerTest {

    private static final String[] HEADER = {"PART NUMBER", "NOMENCLATURE", "QTY"};

    /** The only table of the content list, as step 400 builds it. */
    private static Unit.Table onlyTable(ContentList list) {
        StructuredDocument doc = StructureBuilder.build(list, TestConventions.INSTANCE);
        List<Unit.Table> tables = new ArrayList<>();
        doc.sections().forEach(p -> p.section().units().forEach(u -> {
            if (u instanceof Unit.Table t) {
                tables.add(t);
            }
        }));
        assertEquals(1, tables.size(), "tables");
        return tables.getFirst();
    }

    /** Rows {@code from..to} of a parts list, optionally with the header row first. */
    private static String parts(boolean header, int from, int to) {
        List<String[]> rows = new ArrayList<>();
        if (header) {
            rows.add(HEADER);
        }
        for (int i = from; i <= to; i++) {
            rows.add(new String[]{"5306-01-" + (100_000 + i), "BOLT, HEX HEAD", String.valueOf(i % 9 + 1)});
        }
        return html(rows.toArray(String[][]::new));
    }

    private static List<String> firstCells(NormalizedTable t) {
        return t.rows().stream().map(r -> r.cells().getFirst()).toList();
    }

    @Test
    void eachPageKeepsItsOwnGrid() {
        Unit.Table t = onlyTable(contentList(
                page(table("Table 7-1 Parts", parts(true, 1, 3), 100, 900)),
                page(table("Table 7-1 Parts (Continued)", parts(true, 4, 5), 50, 900))));

        assertEquals(4, t.parts().get(0).grid().rowCount(), "page 1: header and three rows");
        assertEquals(3, t.parts().get(1).grid().rowCount(), "page 2: header repeated and two rows");
        assertEquals(6, t.table().rowCount(), "joined grid: header once, five rows");
    }

    @Test
    void repeatedHeaderOnALaterPageIsRemovedAndRowsKeepTheirPage() {
        NormalizedTable n = TableNormalizer.normalize(onlyTable(contentList(
                page(table("Table 7-1 Parts", parts(true, 1, 3), 100, 900)),
                page(table("Table 7-1 Parts (Continued)", parts(true, 4, 5), 50, 900)))));

        assertEquals(List.of(List.of(HEADER)), n.headerRows());
        assertEquals(List.of("PART NUMBER", "NOMENCLATURE", "QTY"), n.columns());
        assertEquals(5, n.rows().size());
        assertEquals(List.of(0, 0, 0, 1, 1), n.rows().stream().map(Row::pageIdx).toList());
        assertEquals(1, n.removedRows());
        assertTrue(n.issues().isEmpty());
        assertTrue(n.reliable());
        assertTrue(n.pagesExact());
    }

    @Test
    void twoRowHeaderIsNamedPerColumnAndRemovedOnEveryPage() {
        String header = "<tr><td rowspan=2>ITEM</td><td colspan=2>TORQUE</td></tr><tr><td>IN-LB</td><td>N·M</td></tr>";
        String page1 = "<table>" + header + "<tr><td>Hatch dog bolt</td><td>120</td><td>13.6</td></tr></table>";
        String page2 = "<table>" + header + "<tr><td>Hinge pin nut</td><td>250</td><td>28.2</td></tr></table>";

        NormalizedTable n = TableNormalizer.normalize(onlyTable(contentList(
                page(table("Table 6-4 Torque Values", page1, 100, 900)),
                page(table("Table 6-4 Torque Values (Continued)", page2, 50, 900)))));

        assertEquals(2, n.headerRows().size());
        assertEquals(List.of("ITEM", "TORQUE / IN-LB", "TORQUE / N·M"), n.columns());
        assertEquals(List.of("Hatch dog bolt", "Hinge pin nut"), firstCells(n));
        assertEquals(2, n.removedRows());
    }

    @Test
    void headerWithEmptyCellsIsNotExtendedIntoData() {
        String grid = html(new String[]{"ITEM", "", "QTY"}, new String[]{"1", "5306-01-100001", "4"});

        NormalizedTable n = TableNormalizer.normalize(onlyTable(contentList(page(table("Table 1 Parts", grid, 100, 400)))));

        assertEquals(1, n.headerRows().size(), "the second row has a part number, so it is data");
        assertEquals(1, n.rows().size());
    }

    @Test
    void continuedBannerAtTheTopOfAPageIsRemoved() {
        String page2 = "<table><tr><td colspan=3>Table 7-1 Parts (Continued)</td></tr>"
                + parts(false, 4, 5).substring("<table>".length());

        NormalizedTable n = TableNormalizer.normalize(onlyTable(contentList(
                page(table("Table 7-1 Parts", parts(true, 1, 3), 100, 900)),
                page(table("", page2, 50, 900)))));

        assertEquals(5, n.rows().size());
        assertEquals(1, n.removedRows());
    }

    @Test
    void pageWithOtherColumnCountIsReportedNotPadded() {
        String page2 = html(new String[]{"5306-01-100004", "BOLT,", "HEX HEAD", "2"});

        NormalizedTable n = TableNormalizer.normalize(onlyTable(contentList(
                page(table("Table 7-1 Parts", parts(true, 1, 3), 100, 900)),
                page(table("Table 7-1 Parts (Continued)", page2, 50, 900)))));

        assertFalse(n.reliable());
        assertEquals(List.of(new TableIssue.ColumnMismatch(1, 3, 4)), n.issues());
        assertEquals(4, n.rows().getLast().cells().size(), "kept with its own width");
    }

    @Test
    void rowCutByThePageBreakIsJoinedToThePreviousRow() {
        String page1 = html(HEADER, new String[]{"5306-01-100001", "BOLT, HEX HEAD,", "4"});
        String page2 = html(new String[]{"", "CADMIUM PLATED", ""}, new String[]{"5306-01-100002", "NUT", "2"});

        NormalizedTable n = TableNormalizer.normalize(onlyTable(contentList(
                page(table("Table 7-1 Parts", page1, 100, 900)),
                page(table("Table 7-1 Parts (Continued)", page2, 50, 900)))));

        assertEquals(2, n.rows().size());
        assertEquals("BOLT, HEX HEAD, CADMIUM PLATED", n.rows().getFirst().cells().get(1));
        assertEquals(List.of(new TableIssue.SplitRowJoined(1, 1)), n.issues());
    }

    @Test
    void groupValueOfAMergedCellIsCarriedOntoTheNextPage() {
        String[] header = {"ASSEMBLY", "PART NUMBER", "NOMENCLATURE", "QTY"};
        String page1 = html(header, new String[]{"DOOR, OVHD", "5306-01-100001", "BOLT", "4"});
        String page2 = html(new String[]{"", "5306-01-100002", "NUT", "4"},
                new String[]{"", "5306-01-100003", "WASHER", "8"},
                new String[]{"HATCH", "5306-01-100004", "PIN", "1"});

        NormalizedTable n = TableNormalizer.normalize(onlyTable(contentList(
                page(table("Table 7-2 Parts", page1, 100, 900)),
                page(table("Table 7-2 Parts (Continued)", page2, 50, 900)))));

        assertEquals(List.of("DOOR, OVHD", "DOOR, OVHD", "DOOR, OVHD", "HATCH"), firstCells(n));
        assertEquals(List.of(new TableIssue.GroupValueCarried(1, 2, 0), new TableIssue.GroupValueCarried(1, 3, 0)),
                n.issues());
    }

    @Test
    void rowsMergedIntoTheFirstPartByMineruHaveNoPage() {
        // 21 rows in a box 200 units high: MinerU merged the next page's rows into this part.
        NormalizedTable n = TableNormalizer.normalize(onlyTable(contentList(
                page(table("Table 7-1 Parts", parts(true, 1, 20), 700, 900)),
                page(table("", "", 50, 900)))));

        assertEquals(20, n.rows().size());
        assertNull(n.rows().getFirst().pageIdx());
        assertFalse(n.pagesExact());
        assertEquals(0, n.firstPageIdx());
        assertEquals(1, n.lastPageIdx());
    }

    @Test
    void headerRowCountGivenByTheCallerWins() {
        String keyValue = html(new String[]{"Weight", "40 lb"}, new String[]{"Voltage", "115 VAC"});

        NormalizedTable n = TableNormalizer.normalize(
                onlyTable(contentList(page(table("Table 2 Ratings", keyValue, 100, 300)))), 0);

        assertEquals(List.of("Column 1", "Column 2"), n.columns());
        assertEquals(2, n.rows().size());
    }

    @Test
    void headerReprintedInsideAPageAndEmptyRowsAreDropped() {
        String grid = html(HEADER, new String[]{"5306-01-100001", "BOLT", "4"}, new String[]{"", "", ""},
                new String[]{"Part Number", "Nomenclature", "Qty."}, new String[]{"5306-01-100002", "NUT", "2"});

        NormalizedTable n = TableNormalizer.normalize(onlyTable(contentList(page(table("Table 1 Parts", grid, 100, 600)))));

        assertEquals(2, n.rows().size());
        assertEquals(2, n.removedRows());
    }

    @Test
    void tableWithoutAnyRowsNormalizesToNothing() {
        NormalizedTable n = TableNormalizer.normalize(onlyTable(contentList(page(table("Table 1 Parts", "", 100, 600)))));

        assertTrue(n.rows().isEmpty());
        assertTrue(n.columns().isEmpty());
    }

    @Test
    void reprintWithOcrDifferencesIsRemovedAndNamesTheColumn() {
        String garbled = html(new String[][]{
                {"2PART NUMBER", "NOMENCLATURE", "QTY"},
                {"5306-01-100001", "BOLT, HEX HEAD", "2"}});
        String clean = html(new String[][]{
                {"PART  NUMBER", "NOMEN-CLATURE", "QTY"},
                {"5306-01-100002", "BOLT, HEX HEAD", "3"}});
        NormalizedTable n = TableNormalizer.normalize(onlyTable(contentList(
                page(table("Table 7-1 Parts", garbled, 100, 900)),
                page(table("Table 7-1 Parts (Continued)", clean, 50, 900)),
                page(table("Table 7-1 Parts (Continued)", clean.replace("100002", "100003"), 50, 900)))));

        assertEquals(List.of("5306-01-100001", "5306-01-100002", "5306-01-100003"), firstCells(n));
        assertEquals(2, n.removedRows());
        assertEquals(List.of("PART NUMBER", "NOMENCLATURE", "QTY"), n.columns(),
                "reprints agree on the first column; the second differs only in punctuation");
    }

    @Test
    void reprintNeedsHeadingLikeCells() {
        assertTrue(TableNormalizer.reprint(List.of("FIGURE&INDEXNUMBER", "REFDESIG", "PART NUMBER", "IND"),
                List.of("FIGURE & INDEX NUMBER", "REF DESIG", "", "PART NUMBER", "I N D 2")));
        assertFalse(TableNormalizer.reprint(List.of("ITEM", "PART NUMBER", "QTY"),
                List.of("ITEM", "PART 7A20520", "QTY")), "a cell with a part number is data");
        assertFalse(TableNormalizer.reprint(List.of("ITEM", "PART NUMBER", "QTY"),
                List.of("BOLT", "NUT", "QTY")), "one in three is not a reprint");
    }

    @Test
    void spacerColumnsAreRemovedWhenThatRestoresTheWidth() {
        String spaced = html(new String[][]{
                {"PART NUMBER", "", "NOMENCLATURE", "QTY", ""},
                {"5306-01-100004", "", "BOLT, HEX HEAD", "5", ""}});
        String uneven = html(new String[][]{
                {"PART NUMBER", "NOMENCLATURE", "", "QTY"},
                {"5306-01-100005", "BOLT", "HEX HEAD", "6"}});
        NormalizedTable n = TableNormalizer.normalize(onlyTable(contentList(
                page(table("Table 7-1 Parts", parts(true, 1, 3), 100, 900)),
                page(table("Table 7-1 Parts (Continued)", spaced, 50, 900)),
                page(table("Table 7-1 Parts (Continued)", uneven, 50, 900)))));

        assertEquals(List.of("5306-01-100004", "BOLT, HEX HEAD", "5"), n.rows().get(3).cells());
        assertEquals(List.of(new TableIssue.ColumnMismatch(2, 3, 4)), n.issues(),
                "a column with data is not a spacer, so the last page stays four wide");
    }
}
