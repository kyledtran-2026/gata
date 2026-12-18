package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.structure.Caption;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.extraction.table.TableCandidate.Part;
import net.peaxy.gata.intake.extraction.table.TableCandidate.PartStatus;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.HtmlTable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static net.peaxy.gata.intake.mineru.content.Fixtures.html;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pages read again by step 310, put into their table by step 320. */
class ExtractedPartsTest {

    private static final BBox BOX = new BBox(80, 100, 920, 900);
    private static final String CAPTION = "Table 7-8 Platform Parts";

    private static final List<String> HEADER = List.of("PART NUMBER", "DESCRIPTION", "QTY");
    private static final List<List<String>> PAGE_1 = List.of(HEADER,
            List.of("7A20520", "PLATFORM PANEL", "2"),
            List.of("7A20521", "BRACKET", "4"));
    private static final List<List<String>> PAGE_2 = List.of(HEADER,
            List.of("7A20522", "SCREW", "10"));

    private static Part part(int element, int page, PartStatus status) {
        return new Part(element, page, "7-" + (214 + page), BOX, "images/p" + page + ".jpg", status, null);
    }

    private static TableCandidate candidate(TableCategory category, TableCandidate.Source source, List<Part> parts) {
        return new TableCandidate(category, source, parts.getFirst().elementIndex(), CAPTION, "7-3 Parts List",
                parts.stream().map(Part::pageLabel).toList(), 0, 0, parts, TableCandidate.Signals.NONE, List.of(), null);
    }

    private static Unit.TablePart mineru(int element, int page, List<List<String>> rows) {
        return new Unit.TablePart(new ElementRef(page, element, BOX), "images/p" + page + ".jpg",
                Unit.TablePart.Status.EXTRACTED, HtmlTable.parse(html(rows.stream()
                .map(r -> r.toArray(String[]::new)).toArray(String[][]::new))));
    }

    private static Unit.Table unit(Unit.TablePart... parts) {
        return new Unit.Table(Caption.parse(CAPTION), "", HtmlTable.empty(), List.of(parts));
    }

    @Test
    void missingPageTakesItsRereadRowsAndTheTableIsComplete() {
        Unit.TablePart first = mineru(10, 0, PAGE_1);
        Unit.TablePart second = new Unit.TablePart(new ElementRef(1, 20, BOX), "images/p1.jpg",
                Unit.TablePart.Status.NOT_EXTRACTED, HtmlTable.empty());
        TableCandidate c = candidate(TableCategory.REAL_INCOMPLETE, TableCandidate.Source.TABLE_BLOCK,
                List.of(part(10, 0, PartStatus.EXTRACTED), part(20, 1, PartStatus.NOT_EXTRACTED)));

        ExtractedParts.Result r = ExtractedParts.build(c, unit(first, second), Map.of(20, PAGE_2), Map.of());

        assertTrue(r.complete());
        assertEquals(List.of(1), r.reextractedPages());
        assertEquals(HEADER, r.grid().columns());
        assertEquals(3, r.grid().rows().size(), "the header printed again on page 2 is dropped");
        assertEquals(1, r.grid().rows().getLast().pageIdx());
    }

    @Test
    void missingPageWithoutRereadRowsLeavesTheTableIncomplete() {
        Unit.TablePart first = mineru(10, 0, PAGE_1);
        Unit.TablePart second = new Unit.TablePart(new ElementRef(1, 20, BOX), "images/p1.jpg",
                Unit.TablePart.Status.NOT_EXTRACTED, HtmlTable.empty());
        TableCandidate c = candidate(TableCategory.REAL_INCOMPLETE, TableCandidate.Source.TABLE_BLOCK,
                List.of(part(10, 0, PartStatus.EXTRACTED), part(20, 1, PartStatus.NOT_EXTRACTED)));

        ExtractedParts.Result r = ExtractedParts.build(c, unit(first, second), Map.of(), Map.of());

        assertFalse(r.complete());
        assertEquals(2, r.grid().rows().size());
    }

    @Test
    void imagePageJoinedToATableIsFilled() {
        // The classifier adds a Table-labelled image after the table as an IMAGE_ONLY part; MinerU's
        // table unit has no part for it.
        TableCandidate c = candidate(TableCategory.REAL_INCOMPLETE, TableCandidate.Source.TABLE_BLOCK,
                List.of(part(10, 0, PartStatus.EXTRACTED), part(30, 1, PartStatus.IMAGE_ONLY)));

        ExtractedParts.Result r = ExtractedParts.build(c, unit(mineru(10, 0, PAGE_1)), Map.of(30, PAGE_2), Map.of());

        assertTrue(r.complete());
        assertEquals(3, r.grid().rows().size());
    }

    @Test
    void imageTableIsBuiltFromItsGrid() {
        TableCandidate c = candidate(TableCategory.IMAGE_TABLE, TableCandidate.Source.IMAGE_BLOCK,
                List.of(part(40, 0, PartStatus.IMAGE_ONLY)));

        ExtractedParts.Result read = ExtractedParts.build(c, null, Map.of(40, PAGE_1), Map.of());
        ExtractedParts.Result unread = ExtractedParts.build(c, null, Map.of(), Map.of());

        assertTrue(read.complete());
        assertEquals(HEADER, read.grid().columns());
        assertEquals(2, read.grid().rows().size());
        assertFalse(unread.complete());
        assertTrue(unread.grid().rows().isEmpty());
    }

    @Test
    void unreliableTableIsReplacedWhenTheRereadIsReliable() {
        // MinerU read page 2 with a fourth column, so the table has a ColumnMismatch.
        List<List<String>> wide = List.of(List.of("7A20522", "SCREW", "10", "X"));
        TableCandidate c = candidate(TableCategory.REAL_COMPLETE, TableCandidate.Source.TABLE_BLOCK,
                List.of(part(10, 0, PartStatus.EXTRACTED), part(20, 1, PartStatus.EXTRACTED)));
        Unit.Table table = unit(mineru(10, 0, PAGE_1), mineru(20, 1, wide));
        assertFalse(TableNormalizer.normalize(table).reliable());

        ExtractedParts.Result r = ExtractedParts.build(c, table, Map.of(10, PAGE_1, 20, PAGE_2), Map.of());

        assertTrue(r.grid().reliable());
        assertEquals(List.of(0, 1), r.reextractedPages());
        assertEquals(List.of("7A20522", "SCREW", "10"), r.grid().rows().getLast().cells());
    }

    @Test
    void unreliableRereadKeepsMinerusTable() {
        List<List<String>> wide = List.of(List.of("7A20522", "SCREW", "10", "X"));
        TableCandidate c = candidate(TableCategory.REAL_COMPLETE, TableCandidate.Source.TABLE_BLOCK,
                List.of(part(10, 0, PartStatus.EXTRACTED), part(20, 1, PartStatus.EXTRACTED)));
        Unit.Table table = unit(mineru(10, 0, PAGE_1), mineru(20, 1, wide));

        ExtractedParts.Result r = ExtractedParts.build(c, table,
                Map.of(10, PAGE_1, 20, List.of(List.of("PART NUMBER", "DESCRIPTION", "QTY", "NOTE"),
                        List.of("7A20522", "SCREW", "10", "Y"))), Map.of());

        assertFalse(r.grid().reliable());
        assertTrue(r.reextractedPages().isEmpty());
        assertEquals(List.of("7A20522", "SCREW", "10", "X"), r.grid().rows().getLast().cells());
    }
}