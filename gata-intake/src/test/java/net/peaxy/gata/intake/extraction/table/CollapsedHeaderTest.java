package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.structure.StructureBuilder;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.extraction.table.NormalizedTable.TableIssue;
import net.peaxy.gata.intake.extraction.table.TableRepository.DescriptionPlan;
import net.peaxy.gata.intake.extraction.table.TableRepository.SkipReason;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static net.peaxy.gata.intake.mineru.content.Fixtures.contentList;
import static net.peaxy.gata.intake.mineru.content.Fixtures.html;
import static net.peaxy.gata.intake.mineru.content.Fixtures.page;
import static net.peaxy.gata.intake.mineru.content.Fixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A header MinerU fused into one cell, as on pages 2-325 to 2-329 of SG818-SZ-MMM-010. */
class CollapsedHeaderTest {

    /** The header of the hatch usage table on 2-327, as MinerU read it. */
    private static final String FUSED = "ELEV HATCH TYPE LOCATIONLS1IN TRUNK 4THDKLS2IN TRUNK 4THDKLS3IN TRUNK 4THDK"
            + "LS4IN TRUNK THBKLS IN TRUNK MNDKIN TRUNK4THDKLS6IN TRUNK 4THDKLS6IN TRUNK MNDKLS7IN TRUNK 4THOK";

    private static NormalizedTable normalize(String html) {
        ContentList list = contentList(page(table("", html, 100, 900)));
        StructuredDocument doc = StructureBuilder.build(list, TestConventions.INSTANCE);
        Unit.Table unit = TableExtractionStepHandler.tablesByElement(doc).get(0);
        return TableNormalizer.normalize(unit);
    }

    @Test
    void fusedHeaderCellIsReportedAndMakesTheTableUnreliable() {
        NormalizedTable t = normalize(html(
                new String[]{FUSED, "", "", ""},
                new String[]{"LS1", "*", "", "*"},
                new String[]{"LS2", "", "*", "*"}));

        assertTrue(t.headerCollapsed());
        assertFalse(t.reliable());
        TableIssue.CollapsedHeader issue = (TableIssue.CollapsedHeader) t.issues().getFirst();
        assertEquals(0, issue.column());
        assertEquals(FUSED.length(), issue.length());
    }

    @Test
    void ordinaryHeadersAreNotCollapsed() {
        NormalizedTable t = normalize(html(
                new String[]{"SYSTEM FAULT HISTORY 5FAULT DESCRIPTION", "FLT #", "DATE AND TIME"},
                new String[]{"E363-STOP SELECTION ACTIVATED - HMI CTRL STA. #3 - 03 LEVEL AFT", "14635", "12/2/2016"},
                new String[]{"E362-STOP SELECTION ACTIVATED - HMI CTRL STA. #2 - 02 LEVEL STBD", "14634", "12/2/2016"}));

        assertFalse(t.headerCollapsed());
        assertTrue(t.reliable());
    }

    @Test
    void longDataCellsAreNotAHeaderProblem() {
        // 2665: descriptions of a control run past 120 characters in the data rows.
        String description = "SCAN STATE Indicator - REQUIRES SCAN (yellow) indicates at least one stator exceeds the"
                + " time between scans setpoint. The time basis is elapsed real time clock time.";
        NormalizedTable t = normalize(html(
                new String[]{"Position No.", "Control/Indication", "Description"},
                new String[]{"1", "REQUIRES SCAN", description},
                new String[]{"2", "SCAN OK", description}));

        assertFalse(t.headerCollapsed());
    }

    /** The description of the module in Table 3-5's first row, longer than any heading. */
    private static final String MODULE_FUNCTION = "To N-TRON Ethernet switch 7081-ES, Connects to all WESEEA Controller"
            + " Cabinets, Emergency Comm Outlet, EES Transformer, Power Monitor, Wireless Bridge, and HMI stations";

    @Test
    void identifyingRowWithALongDescriptionIsNotACollapsedHeader() {
        // 9240, Table 3-5: the module row is a title, the labels below name the columns.
        NormalizedTable t = normalize(html(
                new String[]{"Rack 0 PLC Slot 3 to N-TRON", "1756-ENBT /516TX-A", "13171-ENBT /7081-ES",
                        "1756 ControlLogix Ethernet / IP Module", MODULE_FUNCTION},
                new String[]{"Connection Point", "I/O Address", "Voltage", "Contacts", "Function"},
                new String[]{"Port 1", "192.168.10.11", "24 VDC", "N/O", "HMI 1"}));

        assertFalse(t.headerCollapsed(), t.issues().toString());
        assertTrue(t.reliable());
        assertEquals(List.of("Connection Point", "I/O Address", "Voltage", "Contacts", "Function"), t.columns());
        assertEquals(1, t.titles().size());
    }

    @Test
    void identifyingRowOverOneRowOfValuesIsNotACollapsedHeader() {
        // 9428, Table 3-31: the module row and its inputs, no label row; the columns are numbered.
        NormalizedTable t = normalize(html(
                new String[]{"Safety I/O", "1791791DS-1B8X0B8", "14021-SIO", "24-VDC 8-IN and 8-OUT Combination Module",
                        "Inputs: " + MODULE_FUNCTION},
                new String[]{"Input 0", "HMI#2 CANCEL E-STOW", "Input 1", "MEE Brake Release Permission", "Input 2"}));

        assertFalse(t.headerCollapsed(), t.issues().toString());
        assertEquals(1, t.rows().size());
    }

    @Test
    void groupRowAndDescriptionsBelowTheHeaderAreData() {
        // 2639, Table 2-22: "JOG/DISPATCH" groups the indicators under it; the description of
        // RUN/STOP RELAY is a sentence. Neither is a header row.
        String sentence = "The platform is allowed to dispatch or jog if all of the RUN/STOP selector switches on the"
                + " control stations are in RUN. If any one of them is in STOP, motion is not allowed.";
        NormalizedTable t = normalize(html(
                new String[]{"Indicator", "Display Variations", "", "Description"},
                new String[]{"JOG/DISPATCH", "", "", ""},
                new String[]{"RUN/STOP RELAY", "", "STOPRUN", sentence},
                new String[]{"DISPATCH PERMIT", "", "GO", "Dispatch is allowed."}));

        assertFalse(t.headerCollapsed(), t.issues().toString());
        assertEquals(1, t.headerRows().size());
        assertEquals(List.of("Indicator", "Display Variations", "Display Variations (2)", "Description"), t.columns());
        assertEquals(List.of("JOG/DISPATCH", "", "", ""), t.rows().getFirst().cells());
        assertEquals(3, t.rows().size());
    }

    @Test
    void realTableWithACollapsedHeaderIsNotDescribed() {
        NormalizedTable grid = new NormalizedTable(List.of("Column 1"), List.of(List.of(FUSED)),
                List.of(new NormalizedTable.Row(1, List.of("LS1"), 0)), 0, 0, 0,
                List.of(new TableIssue.CollapsedHeader(0, 0, FUSED.length())));
        TableCandidate.Part part = new TableCandidate.Part(7, 0, "2-327", new BBox(100, 100, 900, 900), null,
                TableCandidate.PartStatus.EXTRACTED, null);
        TableCandidate real = new TableCandidate(TableCategory.REAL_COMPLETE, TableCandidate.Source.TABLE_BLOCK, 7, null,
                null, List.of("2-327"), 2, 1, List.of(part), TableCandidate.Signals.NONE, List.of(), null);

        // Every page has rows (complete), so only the fused header keeps the table from being described:
        // step 310 found no reliable grid to replace it.
        DescriptionPlan plan = TableExtractionStepHandler.plan(real, grid, true, null, "sha",
                new Refresh(Refresh.Mode.STALE, Instant.now()), "model");

        assertEquals(new DescriptionPlan.Skip(SkipReason.HEADER_COLLAPSED), plan);
        assertEquals("CollapsedHeader", TableRepository.issue(grid.issues().getFirst()).get("type"));
        assertEquals(Map.of("type", "CollapsedHeader", "pageIdx", 0, "column", 0, "length", FUSED.length()),
                TableRepository.issue(grid.issues().getFirst()));
    }
}