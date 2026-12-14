package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.structure.StructureBuilder;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static net.peaxy.gata.intake.mineru.content.Fixtures.contentList;
import static net.peaxy.gata.intake.mineru.content.Fixtures.html;
import static net.peaxy.gata.intake.mineru.content.Fixtures.image;
import static net.peaxy.gata.intake.mineru.content.Fixtures.page;
import static net.peaxy.gata.intake.mineru.content.Fixtures.pageNumber;
import static net.peaxy.gata.intake.mineru.content.Fixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** DRAWING tables linked to their figure by label and sheet when no drawing is on their page. */
class TableFigureLinkTest {

    private static TableCandidate only(ContentList list, Map<Integer, ImageHint> images) {
        TableClassification c = TableClassifier.classify(list, StructureBuilder.build(list, TestConventions.INSTANCE),
                images, true);
        assertEquals(1, c.tables().size(), "candidates");
        return c.tables().getFirst();
    }

    private static String key() {
        return html(new String[]{"Position No.", "Control/Indicator"}, new String[]{"1", "SCAN STATE Indicator"},
                new String[]{"2", "STATOR SELECT button"}, new String[]{"3", "RESET button"});
    }

    @Test
    void legendOnThePageAfterItsDrawingIsLinkedByLabel() {
        // Elements: image 0, page number 1, table 2, page number 3.
        TableCandidate t = only(contentList(
                page(image("Figure 2-45 LSM Stator Monitor", 50, 50, 950, 900), pageNumber("2-109")),
                page(table("Figure 2-45 LSM Stator Monitor", key(), 100, 400), pageNumber("2-110"))), Map.of());

        assertEquals(TableCategory.DRAWING, t.category());
        assertNotNull(t.figure());
        assertEquals(0, t.figure().elementIndex());
        assertEquals("Figure 2-45 LSM Stator Monitor", t.figure().caption());
        assertTrue(t.reasons().getLast().contains("page 2-109"), t.reasons().toString());
    }

    @Test
    void anotherSheetOfTheFigureIsNotLinked() {
        // Figure 2-57: sheet 1 is an image, sheet 3 a grid; they are separate drawings.
        TableCandidate t = only(contentList(
                page(image("Figure 2-57 WESEEA Status (Sheet 1 of 10)", 50, 50, 950, 900)),
                page(table("Figure 2-57 WESEEA Status (Sheet 3 of 10)", key(), 100, 400))), Map.of());

        assertEquals(TableCategory.DRAWING, t.category());
        assertNull(t.figure());
    }

    @Test
    void sameSheetIsLinkedAndTheNearestImageWins() {
        TableCandidate t = only(contentList(
                page(image("Figure 1-26 Control Stations (Sheet 2 of 11)", 50, 50, 950, 900)),
                page(image("Figure 1-26 Control Stations (Sheet 2 of 11)", 50, 50, 950, 600),
                        table("Figure 1-26 Control Stations (Sheet 2 of 11)", key(), 650, 900))), Map.of());

        assertEquals(1, t.figure().elementIndex(), "the drawing on the table's own page");
    }

    @Test
    void figureTooFarAwayIsNotLinked() {
        // A reused number ("Figure 1" in another appendix) four pages away.
        TableCandidate t = only(contentList(
                page(image("Figure 1 Overview", 50, 50, 950, 900)),
                page(pageNumber("A-2")), page(pageNumber("A-3")), page(pageNumber("A-4")),
                page(table("Figure 1 Overview", key(), 100, 400))), Map.of());

        assertNull(t.figure());
    }

    @Test
    void decorativeImageWithTheLabelIsNotLinked() {
        TableCandidate t = only(contentList(
                page(image("Figure 2-45 LSM Stator Monitor", 50, 50, 950, 900)),
                page(table("Figure 2-45 LSM Stator Monitor", key(), 100, 400))),
                Map.of(0, new ImageHint(0, "ICON_OR_LOGO", true, 0)));

        assertNull(t.figure());
    }
}
