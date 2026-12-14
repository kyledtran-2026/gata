package net.peaxy.gata.intake.extraction.table;

import org.junit.jupiter.api.Test;

import net.peaxy.gata.intake.mineru.content.BBox;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Fixes from the first step-26 run on SG818-SZ-MMM-010. */
class ReextractionFixesTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> rowSchema(int columns) {
        Map<String, Object> props = (Map<String, Object>) TableImageReader.schema(columns).schema().get("properties");
        return (Map<String, Object>) ((Map<String, Object>) props.get("rows")).get("items");
    }

    @Test
    void continuationPageRowsHaveExactlyTheTablesWidth() {
        // Tables 2-12 to 2-41: three columns, but up to seven display-variation images across.
        Map<String, Object> row = rowSchema(3);
        assertEquals(3, row.get("minItems"));
        assertEquals(3, row.get("maxItems"));
    }

    @Test
    void firstPageRowsAreBoundedOnly() {
        Map<String, Object> row = rowSchema(0);
        assertFalse(row.containsKey("minItems"));
        assertEquals(TableImageReader.MAX_COLUMNS, row.get("maxItems"));
    }

    @Test
    void continuationPromptSaysWhereExtraValuesGo() {
        TableImageReader reader = new TableImageReader(null, null, null);
        String prompt = reader.userPrompt(new TableImageReader.Context("sg818-sz-mmm-010", null, "Table 2-20", "2-84",
                List.of("Indicator", "Display Variations", "Description")));

        assertTrue(prompt.contains("exactly 3 cells in every row"), prompt);
        assertTrue(prompt.contains("separated by \" / \""), prompt);
        assertTrue(reader.userPrompt(new TableImageReader.Context("d", null, null, null, List.of()))
                .contains("Take the columns from the table's header"));
    }

    // ---------------------------------------------------------------- replacing

    private static NormalizedTable table(int rows, boolean reliable) {
        List<NormalizedTable.Row> out = new ArrayList<>();
        for (int i = 1; i <= rows; i++) {
            out.add(new NormalizedTable.Row(i, List.of("LS" + i, "*"), 664));
        }
        List<NormalizedTable.TableIssue> issues = reliable ? List.of()
                : List.of(new NormalizedTable.TableIssue.CollapsedHeader(664, 0, 198));
        return new NormalizedTable(List.of("A", "B"), List.of(List.of("A", "B")), out, 664, 664, 0, issues);
    }

    @Test
    void emptyRereadDoesNotReplaceATableWithRows() {
        // 5002: MinerU's 23 rows under a collapsed header; the re-read came out with none.
        assertFalse(ExtractedParts.replaces(table(0, true), table(23, false)));
    }

    @Test
    void rereadWithFarFewerRowsDoesNotReplace() {
        assertFalse(ExtractedParts.replaces(table(5, true), table(23, false)));
    }

    @Test
    void reliableRereadWithTheRowsReplaces() {
        // Table 2-14: every page re-read, reliable, about as many rows as MinerU's.
        assertTrue(ExtractedParts.replaces(table(19, true), table(19, false)));
        assertTrue(ExtractedParts.replaces(table(12, true), table(23, false)), "half or more is enough");
    }

    @Test
    void unreliableRereadNeverReplaces() {
        assertFalse(ExtractedParts.replaces(table(23, false), table(23, false)));
    }

    // ---------------------------------------------------------------- column names of unreliable tables

    private static TableCandidate threePageTable() {
        List<TableCandidate.Part> parts = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            parts.add(new TableCandidate.Part(2868 + i * 3, 497 + i, "2-" + (158 + i), new BBox(50, 100, 950, 900),
                    "images/t" + i + ".jpg", TableCandidate.PartStatus.EXTRACTED, null));
        }
        return new TableCandidate(TableCategory.REAL_COMPLETE, TableCandidate.Source.TABLE_BLOCK, 2868,
                "Table 2-41 Typical HMI Touchscreen Controls and Indicators", null, List.of("2-158", "2-159", "2-160"),
                32, 3, parts, TableCandidate.Signals.NONE, List.of(), null);
    }

    private static NormalizedTable grid(NormalizedTable.TableIssue issue) {
        return new NormalizedTable(List.of("Indicator", "Display Variations", "Description"),
                List.of(List.of("Indicator", "Display Variations", "Description")),
                List.of(new NormalizedTable.Row(1, List.of("RUN/STOP RELAY", "STOP / RUN", "Platform may move."), 497)),
                497, 499, 0, List.of(issue));
    }

    @Test
    void pagesThatDifferInWidthAreAllReadWithTheFirstPagesColumns() {
        // Table 2-41: MinerU's first page has 3 columns, page 2-162 has 7.
        List<ReextractionTargets.Target> targets = ReextractionTargets.forTable(threePageTable(),
                grid(new NormalizedTable.TableIssue.ColumnMismatch(501, 3, 7)));

        assertEquals(3, targets.size());
        targets.forEach(t -> assertEquals(List.of("Indicator", "Display Variations", "Description"), t.columns(),
                "page " + t.part().pageLabel()));
        assertEquals(ReextractionTargets.Reason.UNRELIABLE, targets.getFirst().reason());
    }

    @Test
    void collapsedHeaderGivesNoColumnNames() {
        List<ReextractionTargets.Target> targets = ReextractionTargets.forTable(threePageTable(),
                grid(new NormalizedTable.TableIssue.CollapsedHeader(497, 0, 198)));

        targets.forEach(t -> assertTrue(t.columns().isEmpty(), "page " + t.part().pageLabel()));
    }
}
