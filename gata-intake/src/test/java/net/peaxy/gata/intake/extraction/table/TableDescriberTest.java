package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.table.NormalizedTable.Row;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TableDescriberTest {

    private static NormalizedTable table(int rows, String longCell) {
        List<Row> out = new ArrayList<>();
        for (int i = 1; i <= rows; i++) {
            out.add(new Row(i, List.of("6-225-" + i, i == 1 ? longCell : "7A2900" + i, "PLATFORM | PANEL"), 216));
        }
        return new NormalizedTable(List.of("FIGURE & INDEX NUMBER", "PART NUMBER", "DESCRIPTION"), List.of(), out,
                216, 227, 11, List.of());
    }

    @Test
    void promptShowsTheFirstRowsAndTheTrueSize() {
        String prompt = TableDescriber.userPrompt(new TableDescriber.Input("SG818-SZ-MMM-040", "7-3 Parts List",
                "Table 7-83 Platform Main Panel Parts Breakdown", List.of("7-217", "7-228"), table(214, "7A20520")), 25, 200);

        assertTrue(prompt.contains("Pages: 7-217 to 7-228"));
        assertTrue(prompt.contains("Size: 214 rows, 3 columns; the first 25 rows are shown"));
        assertTrue(prompt.contains("| 6-225-25 |"));
        assertFalse(prompt.contains("| 6-225-26 |"));
        assertTrue(prompt.contains("| PLATFORM / PANEL |"), "a pipe in a cell would break the grid");
    }

    @Test
    void longCellsAreCutAtASpace() {
        String longCell = "STATOR RAIL ASSY 2.4M LH ".repeat(20);
        String prompt = TableDescriber.userPrompt(new TableDescriber.Input("doc", null, null, List.of(), table(1, longCell)), 25, 60);

        assertTrue(prompt.contains("| 6-225-1 | STATOR RAIL ASSY 2.4M LH STATOR RAIL ASSY 2.4M LH STATOR ... |"), prompt);
        assertTrue(prompt.contains("Section: (none)"));
        assertTrue(prompt.contains("Size: 1 rows, 3 columns\n"), "no 'first rows shown' note when all are shown");
    }

    @Test
    void truncateKeepsShortTextAndCutsLongTextAtASpace() {
        assertEquals("7A20520", TableDescriber.truncate("7A20520", 10));
        assertEquals("NUT, SLFLKG ...", TableDescriber.truncate("NUT, SLFLKG NON-METALLIC", 14));
    }
}
