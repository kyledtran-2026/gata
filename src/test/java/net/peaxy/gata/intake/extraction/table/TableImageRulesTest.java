package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.structure.Caption;
import net.peaxy.gata.intake.extraction.table.TableCandidate.Part;
import net.peaxy.gata.intake.extraction.table.TableCandidate.PartStatus;
import net.peaxy.gata.intake.mineru.content.BBox;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The image rules of {@link TableClassifier}, on cases from SG818-SZ-MMM-010. */
class TableImageRulesTest {

    private static final BBox BOX = new BBox(100, 100, 900, 800);

    private static ImageHint table(int callouts) {
        return new ImageHint(1, "TABLE", false, callouts);
    }

    @Test
    void figureLabelKeepsATableImageAFigure() {
        // Figure 1-26 sheet 1 (drawing with a legend), Figure 3-70 (flowchart): the model said TABLE.
        assertNull(TableClassifier.tableImageReason(table(0),
                Caption.parse("Figure 1-26 Arrangement of Control Stations (Sheet 1 of 11) LS1, FR 59 - 64")));
        assertNull(TableClassifier.tableImageReason(table(0),
                Caption.parse("Figure 3-70 LS5 Dispatch from Main Deck to Hold (Sheet 1 of 3)")));
    }

    @Test
    void tableLabelOrNoLabelWithoutCalloutsIsATable() {
        assertNotNull(TableClassifier.tableImageReason(table(0),
                Caption.parse("Table 2-38 Manual Operations Menu Display - Continued")));
        assertNotNull(TableClassifier.tableImageReason(table(0), Caption.NONE), "5015, Usage Per Location Table");
    }

    @Test
    void uncaptionedTableImageWithCalloutsIsADrawing() {
        // 9810, Lower Stage UCAP Power Panel Schematic: 8 callouts.
        assertNull(TableClassifier.tableImageReason(table(8), Caption.NONE));
    }

    @Test
    void otherKindsAndDecorativeImagesAreNotTables() {
        assertNull(TableClassifier.tableImageReason(new ImageHint(1, "DIAGRAM", false, 0), Caption.NONE));
        assertNull(TableClassifier.tableImageReason(new ImageHint(1, "TABLE", true, 0), Caption.NONE));
        assertNull(TableClassifier.tableImageReason(null, Caption.parse("Table 1-1 Parts")));
    }

    // ---------------------------------------------------------------- continuations

    private static TableCandidate real(int element, int pageIdx, String pageLabel, String caption) {
        Part part = new Part(element, pageIdx, pageLabel, BOX, "images/t.jpg", PartStatus.EXTRACTED, null);
        return new TableCandidate(TableCategory.REAL_COMPLETE, TableCandidate.Source.TABLE_BLOCK, element, caption, null,
                List.of(pageLabel), 3, 4, List.of(part), TableCandidate.Signals.NONE, List.of("Captioned as a table"), null);
    }

    private static TableCandidate image(int element, int pageIdx, String pageLabel, String caption) {
        Part part = new Part(element, pageIdx, pageLabel, BOX, "images/i.jpg", PartStatus.IMAGE_ONLY, null);
        return new TableCandidate(TableCategory.IMAGE_TABLE, TableCandidate.Source.IMAGE_BLOCK, element, caption, null,
                List.of(pageLabel), 0, 0, List.of(part), TableCandidate.Signals.NONE, List.of("image"), null);
    }

    @Test
    void continuationImageJoinsItsTable() {
        // Table 2-38 on 2-144 (element 2819), its continued page 2-145 as image 2822.
        List<TableCandidate> tables = new ArrayList<>(List.of(real(2819, 200, "2-144", "Table 2-38 Manual Operations Menu Display")));
        String caption = "Table 2-38 Manual Operations Menu Display - Continued";

        assertTrue(TableClassifier.joinContinuedTable(tables, image(2822, 201, "2-145", caption), Caption.parse(caption)));

        TableCandidate joined = tables.getFirst();
        assertEquals(TableCategory.REAL_INCOMPLETE, joined.category());
        assertEquals(List.of(2819, 2822), joined.parts().stream().map(Part::elementIndex).toList());
        assertEquals(PartStatus.IMAGE_ONLY, joined.parts().getLast().status());
        assertEquals(List.of("2-144", "2-145"), joined.pages());
        assertEquals(1, tables.size());
    }

    @Test
    void continuationJoinsTheNearestTableWithTheLabel() {
        // Table 2-42 runs over three pages; another Table 2-42 earlier must not take the image.
        List<TableCandidate> tables = new ArrayList<>(List.of(
                real(2700, 190, "2-160", "Table 2-42 Lockouts"),
                real(2899, 198, "2-169", "Table 2-42 Lockouts")));
        String caption = "Table 2-42 Lockouts - Continued";

        assertTrue(TableClassifier.joinContinuedTable(tables, image(2908, 199, "2-170", caption), Caption.parse(caption)));
        assertEquals(TableCategory.REAL_COMPLETE, tables.get(0).category());
        assertEquals(TableCategory.REAL_INCOMPLETE, tables.get(1).category());
    }

    @Test
    void noContinuationAcrossTooManyPagesOrAnotherLabel() {
        List<TableCandidate> tables = new ArrayList<>(List.of(real(10, 100, "2-1", "Table 2-1 Parts")));

        assertFalse(TableClassifier.joinContinuedTable(tables, image(20, 104, "2-5", "Table 2-1 Parts"),
                Caption.parse("Table 2-1 Parts")), "four pages later");
        assertFalse(TableClassifier.joinContinuedTable(tables, image(20, 101, "2-2", "Table 2-2 Tools"),
                Caption.parse("Table 2-2 Tools")), "another label");
        assertFalse(TableClassifier.joinContinuedTable(tables, image(20, 101, "2-2", null), Caption.NONE), "no label");
        assertEquals(TableCategory.REAL_COMPLETE, tables.getFirst().category());
    }
}
