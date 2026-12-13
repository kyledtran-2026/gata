package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.table.DrawingTableSerializer.Figure;
import net.peaxy.gata.intake.extraction.table.DrawingTableSerializer.Input;
import net.peaxy.gata.intake.extraction.table.TableRowSerializer.Chunk;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Chunks for the DRAWING tables of SG818-SZ-MMM-010. */
class DrawingTableSerializerTest {

    private static NormalizedTable.Row row(int no, String... cells) {
        return new NormalizedTable.Row(no, List.of(cells), 72);
    }

    @Test
    void calloutKeyIsChunkedWithItsFigure() {
        // 2665: Figure 2-45, linked to screenshot 2663 with its callouts.
        Input t = new Input("Figure 2-45 Typical HMI Touchscreen Controls and Indicators: LSM Stator Monitor",
                "2-3 HMI Operation", List.of("2-109", "2-111"), List.of(),
                List.of("Position No.", "Control/Indication", "Description"),
                List.of(row(1, "1", "REQUIRES SCAN", "At least one stator exceeds the time between scans."),
                        row(2, "2", "SCAN OK", "Every stator was scanned in time.")),
                false,
                new Figure("LSM Stator Monitor screen", "HMI screen showing the scan state of each stator.",
                        List.of("1: SCAN STATE indicator", "2: STATOR SELECT button")));

        List<Chunk> chunks = DrawingTableSerializer.serialize(t, 2000);

        assertEquals(2, chunks.size());
        Chunk head = chunks.getFirst();
        assertEquals(Chunk.Kind.DESCRIPTION, head.kind());
        assertTrue(head.text().startsWith("Figure 2-45 Typical HMI"), head.text());
        assertTrue(head.text().contains("Pages: 2-109 to 2-111"), head.text());
        assertTrue(head.text().contains("Figure: LSM Stator Monitor screen. HMI screen showing"), head.text());
        assertTrue(head.text().contains("Callouts: 1: SCAN STATE indicator; 2: STATOR SELECT button"), head.text());
        assertTrue(head.text().endsWith("Rows: 2"), head.text());
        assertTrue(chunks.get(1).text().contains("Position No.: 1 | Control/Indication: REQUIRES SCAN"), chunks.get(1).text());
    }

    @Test
    void legendWithoutFigureKeepsItsRows() {
        // 1485: Figure 1-26 sheet 2, whose drawing MinerU did not output.
        Input t = new Input("Figure 1-26 Arrangement of Control Stations (Sheet 2 of 11) LS2, FR 64 - 70", null,
                List.of("1-72"), List.of(), List.of("FDCS", "Flight Deck Control Station"),
                List.of(row(1, "EPCS", "Explosion-Proof Control Station"), row(2, "MCS", "Maintenance Control Station")),
                false, null);

        List<Chunk> chunks = DrawingTableSerializer.serialize(t, 2000);

        assertFalse(chunks.getFirst().text().contains("Figure:"));
        assertTrue(chunks.get(1).text().contains("FDCS: EPCS | Flight Deck Control Station: Explosion-Proof Control Station"));
    }

    /** Figure 2-57: one actuator per column, the same few states repeated down every column. */
    private static Input statusScreen() {
        List<String> columns = List.of("A_LS5_4D_01 DOOR VERT SLIDE", "A_LS5_4D_02 DOOR VERT SLIDE",
                "A_LS5_4D_03 DOG SLIDING", "A_LS5_4D_04 DOOR RAMP", "A_LS5_4D_05 DOOR RAMP");
        String[] states = {"EXTENDED", "EXTENDING", "RETRACTED", "RETRACTING", "FAULT", "BYPASSED"};
        List<NormalizedTable.Row> rows = new ArrayList<>();
        rows.add(row(1, "VIRTUAL ACTUATOR 1", "", "", "VIRTUAL ACTUATOR 2", ""));
        for (int i = 0; i < 21; i++) {
            String s = states[i % states.length];
            rows.add(row(i + 2, s, s, s, s, s));
        }
        return new Input("Figure 2-57 Typical HMI Touchscreen Controls and Indicators: WESEEA Status (Sheet 3 of 10)",
                null, List.of("2-134"), List.of(), columns, rows, false, null);
    }

    @Test
    void statusScreenIsWrittenAsEachColumnsValues() {
        List<Chunk> chunks = DrawingTableSerializer.serialize(statusScreen(), 2000);

        assertEquals(2, chunks.size());
        Chunk values = chunks.get(1);
        assertEquals(Chunk.Kind.ROWS, values.kind());
        assertEquals(1, values.firstRow());
        assertEquals(22, values.lastRow());
        assertTrue(values.text().contains("(values shown in 22 rows)"), values.text());
        assertTrue(values.text().contains(
                "A_LS5_4D_01 DOOR VERT SLIDE: VIRTUAL ACTUATOR 1; EXTENDED; EXTENDING; RETRACTED; RETRACTING; FAULT; BYPASSED"),
                values.text());
        assertTrue(values.text().contains("A_LS5_4D_03 DOG SLIDING: EXTENDED;"), "an empty first cell is skipped");
    }

    @Test
    void valuesAreSplitBetweenColumnsWhenTooLong() {
        List<Chunk> chunks = DrawingTableSerializer.serialize(statusScreen(), 400);

        assertTrue(chunks.size() > 2, "several value chunks");
        chunks.stream().skip(1).forEach(c -> assertTrue(c.text().startsWith("Figure 2-57"), "each names the figure"));
    }

    @Test
    void historyWithDistinctRowsStaysRows() {
        // 2524: a fault history, every row a different fault.
        List<NormalizedTable.Row> rows = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            rows.add(row(i + 1, String.valueOf(14635 - i), "12/2/2016 -- 13:4" + i, "E36" + i + "-STOP SELECTION ACTIVATED"));
        }
        assertFalse(DrawingTableSerializer.screenGrid(rows));
    }

    @Test
    void collapsedHeaderGivesOnlyTheHeadChunk() {
        // 5011: the hatch and door usage table on 2-329, header fused into one cell.
        Input t = new Input("Figure 2-86 Door Manual Operation Component Identification (Sheet 1 of 2)", null,
                List.of("2-329"), List.of(), List.of("ELEV DOOR TYPE LOCATIONLS#1 36X80 VS UP ..."),
                List.of(row(1, "ELEV DOOR TYPE LOCATIONLS#1 36X80 VS UP ...", "*")), true, null);

        List<Chunk> chunks = DrawingTableSerializer.serialize(t, 2000);

        assertEquals(1, chunks.size());
        assertTrue(chunks.getFirst().text().contains("not readable"), chunks.getFirst().text());
        assertFalse(chunks.getFirst().text().contains("Columns:"), "the fused header is not shown as columns");
    }
}
