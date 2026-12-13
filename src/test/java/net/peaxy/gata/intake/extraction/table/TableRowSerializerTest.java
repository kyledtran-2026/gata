package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.table.NormalizedTable.Row;
import net.peaxy.gata.intake.extraction.table.TableRowSerializer.Chunk;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TableRowSerializerTest {

    private static final List<String> COLUMNS = List.of("FIGURE & INDEX NUMBER", "PART NUMBER", "DESCRIPTION", "QTY PER ASSY");

    private static List<Row> rows(int n) {
        List<Row> rows = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            rows.add(new Row(i, List.of("6-225-" + i, "7A2" + (1000 + i), "SCREW, PHS, NO.10-32UNF", String.valueOf(i % 4 + 1)),
                    216 + i / 10));
        }
        return rows;
    }

    private static TableRowSerializer.Input table(List<Row> rows, TableDescription description) {
        return new TableRowSerializer.Input("Table 7-83 Platform Main Panel Parts Breakdown",
                "7-3 Parts List > Lower Stage", List.of("7-217", "7-228"), COLUMNS, rows, description);
    }

    @Test
    void rowsAreNamedPairsAndEmptyCellsAreLeftOut() {
        Row row = new Row(3, List.of("6-225-3", "", "NUT, SLFLKG", "4", "extra"), 217);

        assertEquals("FIGURE & INDEX NUMBER: 6-225-3 | DESCRIPTION: NUT, SLFLKG | QTY PER ASSY: 4 | Column 5: extra",
                TableRowSerializer.rowText(COLUMNS, row));
    }

    @Test
    void everyRowChunkNamesTheTableAndItsRowsAndStaysUnderTheLimit() {
        List<Chunk> chunks = TableRowSerializer.serialize(table(rows(40), null), 600);

        assertTrue(chunks.size() > 2);
        int next = 1;
        for (Chunk c : chunks) {
            assertEquals(Chunk.Kind.ROWS, c.kind());
            assertTrue(c.text().startsWith("Table 7-83 Platform Main Panel Parts Breakdown (rows " + c.firstRow() + "-"),
                    c.text());
            assertTrue(c.text().contains("Section: 7-3 Parts List > Lower Stage"));
            assertTrue(c.text().length() <= 600, "chunk of " + c.text().length());
            assertEquals(next, c.firstRow(), "rows are neither lost nor repeated");
            next = c.lastRow() + 1;
        }
        assertEquals(41, next);
        assertEquals(List.of(216), chunks.getFirst().pageIdxs());
        assertTrue(chunks.getLast().pageIdxs().contains(220));
    }

    @Test
    void rowLongerThanTheLimitIsAChunkOfItsOwn() {
        String longText = "STATOR RAIL ASSY, 2.4M, LH BELOW SWING SECT (FOR LOCATIONS, REFER TO TABLE 7-10) ".repeat(10);
        List<Row> rows = List.of(new Row(1, List.of("6-122-1", "7A50076", "BOLT", "2"), 48),
                new Row(2, List.of("6-122-2", "7A50077", longText, "2"), 48),
                new Row(3, List.of("6-122-3", "7A50078", "NUT", "2"), 49));

        List<Chunk> chunks = TableRowSerializer.serialize(table(rows, null), 400);

        assertEquals(List.of(1, 2, 3), chunks.stream().map(Chunk::firstRow).toList());
        assertEquals("Table 7-83 Platform Main Panel Parts Breakdown (row 2 of 3)", chunks.get(1).text().lines().findFirst().orElseThrow());
    }

    @Test
    void describedTableStartsWithItsDescriptionChunk() {
        TableDescription d = new TableDescription(TableDescription.Kind.PARTS_LIST, "Platform main panel parts",
                "Lists the replaceable parts of the lower stage platform main panel.",
                "It covers enclosures, fasteners, and PLC modules with their part numbers and quantities.",
                List.of(new TableDescription.ColumnNote("IND", "indenture level in the assembly")),
                List.of("platform main panel", "PLC"));

        List<Chunk> chunks = TableRowSerializer.serialize(table(rows(3), d), 1500);

        Chunk first = chunks.getFirst();
        assertEquals(Chunk.Kind.DESCRIPTION, first.kind());
        assertEquals("""
                Table 7-83 Platform Main Panel Parts Breakdown
                Section: 7-3 Parts List > Lower Stage
                Pages: 7-217 to 7-228
                Platform main panel parts.
                Lists the replaceable parts of the lower stage platform main panel. It covers enclosures, fasteners, and PLC modules with their part numbers and quantities.
                Columns: IND (indenture level in the assembly)
                Rows: 3""", first.text());
        assertEquals(2, chunks.size());
    }
}
