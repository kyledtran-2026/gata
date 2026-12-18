package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.structure.Caption;
import net.peaxy.gata.intake.extraction.structure.StructureBuilder;
import net.peaxy.gata.intake.extraction.table.PartProbe.Orientation;
import net.peaxy.gata.intake.extraction.table.PartProbe.TextLayer;
import net.peaxy.gata.intake.extraction.table.TableCandidate.PartStatus;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static net.peaxy.gata.intake.mineru.content.Fixtures.block;
import static net.peaxy.gata.intake.mineru.content.Fixtures.contentList;
import static net.peaxy.gata.intake.mineru.content.Fixtures.footer;
import static net.peaxy.gata.intake.mineru.content.Fixtures.html;
import static net.peaxy.gata.intake.mineru.content.Fixtures.image;
import static net.peaxy.gata.intake.mineru.content.Fixtures.page;
import static net.peaxy.gata.intake.mineru.content.Fixtures.pageNumber;
import static net.peaxy.gata.intake.mineru.content.Fixtures.table;
import static net.peaxy.gata.intake.mineru.content.Fixtures.title;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TableClassifierTest {

    private static final TestConventions CONVENTIONS = TestConventions.INSTANCE;

    /** Classified as after step 300, with no image described as anything. */
    private static TableClassification classify(ContentList list) {
        return classify(list, Map.of());
    }

    private static TableClassification classify(ContentList list, Map<Integer, ImageHint> images) {
        return TableClassifier.classify(list, StructureBuilder.build(list, CONVENTIONS), images, true);
    }

    private static TableCandidate only(TableClassification c) {
        assertEquals(1, c.tables().size(), "candidates");
        return c.tables().getFirst();
    }

    /** What step 300 stores for an image it described as a table. */
    private static ImageHint tableImage(int element, int callouts) {
        return new ImageHint(element, "TABLE", false, callouts);
    }

    /** A parts list with a header row and {@code n} data rows. */
    private static String partsList(int n) {
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[]{"PART NUMBER", "NOMENCLATURE", "QTY"});
        for (int i = 1; i <= n; i++) {
            rows.add(new String[]{"1234-" + i, "BOLT, HEX HEAD", String.valueOf(i)});
        }
        return html(rows.toArray(String[][]::new));
    }

    private static String legend() {
        return html(new String[]{"FDCS", "Flight Deck Control Station"}, new String[]{"EPCS", "Explosion-Proof Control Station"},
                new String[]{"MCS", "Maintenance Control Station"});
    }

    /** A large image whose caption MinerU delivered as several lines (spans), as on Figure 1-26. */
    private static Map<String, Object> imageWithCaptionLines(int y0, int y1, String... lines) {
        List<Map<String, Object>> spans = Arrays.stream(lines)
                .map(line -> Map.<String, Object>of("type", "text", "content", line))
                .toList();
        return block("image", Map.of("image_source", Map.of("path", "images/i" + y0 + ".jpg"),
                "image_caption", spans, "image_footnote", List.of()), 50, y0, 950, y1);
    }

    @Test
    void captionedTableWithRowsIsCompleteAndKeepsItsSection() {
        TableCandidate t = only(classify(contentList(
                page(title("PARTS LIST"), table("Table 7-1 Hatch Parts", partsList(3), 150, 400)))));

        assertEquals(TableCategory.REAL_COMPLETE, t.category());
        assertEquals("Table 7-1 Hatch Parts", t.caption());
        assertEquals("PARTS LIST", t.sectionPath());
        assertEquals(4, t.rows());
        assertEquals(3, t.columns());
        assertTrue(t.signals().tableCaption());
        assertTrue(t.partsToExtract().isEmpty());
    }

    @Test
    void continuationPageWithoutRowsMakesTheTableIncomplete() {
        // First part: 4 rows in a box 800 units high, so MinerU did not move later rows into it.
        TableClassification c = classify(contentList(
                page(table("Table 7-8 Door Parts", partsList(3), 100, 900), pageNumber("7-10")),
                page(table("", "", 50, 900), pageNumber("7-11"))));

        TableCandidate t = only(c);
        assertEquals(TableCategory.REAL_INCOMPLETE, t.category());
        assertEquals(List.of("7-10", "7-11"), t.pages());
        assertEquals(1, t.partsToExtract().size());
        TableCandidate.Part missing = t.partsToExtract().getFirst();
        assertEquals(1, missing.pageIdx());
        assertEquals(PartStatus.NOT_EXTRACTED, missing.status());
        assertEquals("images/t50.jpg", missing.imagePath());
        assertTrue(t.reasons().contains("No rows on page(s) 7-11"));
        assertEquals(1, c.summary().partsToExtract());
        assertEquals(1, c.summary().categories().get(TableCategory.REAL_INCOMPLETE));
    }

    @Test
    void continuationMergedIntoTheFirstPartIsComplete() {
        // 21 rows cannot fit in a box 200 units high: MinerU put the next page's rows in the first part.
        TableCandidate t = only(classify(contentList(
                page(table("Table 7-1 Parts", partsList(20), 700, 900)),
                page(table("", "", 50, 900)))));

        assertEquals(TableCategory.REAL_COMPLETE, t.category());
        assertEquals(PartStatus.MERGED_INTO_FIRST, t.parts().get(1).status());
    }

    @Test
    void uncaptionedTableOnFoldoutPageBelongsToTheDrawing() {
        TableCandidate t = only(classify(contentList(
                page(pageNumber("FP-3"), image("", 50, 50, 950, 700), table("", partsList(5), 720, 950)))));

        assertEquals(TableCategory.DRAWING, t.category());
        assertTrue(t.signals().foldoutPage());
        assertEquals("Uncaptioned on foldout page FP-3", t.reasons().getFirst());
        assertNotNull(t.figure());
        assertEquals(1, t.figure().elementIndex());
    }

    @Test
    void uncaptionedTableUnderAFooterFigureTitleBelongsToTheDrawing() {
        TableCandidate t = only(classify(contentList(
                page(table("", partsList(5), 100, 300), footer("Figure FO-45 Platform, LS4 (Sheet 3 of 11)")))));

        assertEquals(TableCategory.DRAWING, t.category());
        assertTrue(t.signals().figureTitleFooter());
        assertNull(t.figure(), "no image on the page to attach to");
    }

    @Test
    void uncaptionedTableNextToALargeFigureIsItsLegend() {
        String legend = html(new String[]{"1", "Dog wedge"}, new String[]{"2", "Hatch cover"}, new String[]{"3", "Hinge pin"});
        TableCandidate t = only(classify(contentList(
                page(image("Figure 6-1 Main Deck Flush Hatch", 100, 100, 900, 600), table("", legend, 650, 850)))));

        assertEquals(TableCategory.DRAWING, t.category());
        assertTrue(t.signals().largeFigureOnPage());
        assertEquals("Figure 6-1 Main Deck Flush Hatch", t.figure().caption());
    }

    @Test
    void tableCaptionOutweighsADrawingOnThePage() {
        TableCandidate t = only(classify(contentList(
                page(pageNumber("FP-3"), image("", 100, 100, 900, 600), table("Table FO-2 Parts", partsList(4), 650, 900)))));

        assertEquals(TableCategory.REAL_COMPLETE, t.category());
        assertTrue(t.signals().foldoutPage(), "signal reported even though the caption decided");
    }

    @Test
    void smallImageOnThePageIsNotADrawing() {
        TableCandidate t = only(classify(contentList(
                page(image("", 100, 100, 200, 200), table("", partsList(4), 300, 600)))));

        assertEquals(TableCategory.REAL_COMPLETE, t.category());
    }

    @Test
    void largeImageThatStep25CalledDecorativeIsNotADrawing() {
        ContentList list = contentList(page(image("", 50, 50, 950, 500), table("", partsList(4), 550, 900)));
        TableCandidate t = only(classify(list, Map.of(0, new ImageHint(0, "ICON_OR_LOGO", true, 0))));

        assertEquals(TableCategory.REAL_COMPLETE, t.category());
    }

    @Test
    void titleBlockTermsMakeADrawingTableWithoutAnyImage() {
        String titleBlock = html(new String[]{"DWG NO", "SG818-1234"}, new String[]{"SHEET", "3 OF 11"},
                new String[]{"SCALE", "NONE"}, new String[]{"CAGE CODE", "53711"});
        TableCandidate t = only(classify(contentList(page(table("", titleBlock, 800, 950)))));

        assertEquals(TableCategory.DRAWING, t.category());
        assertEquals(List.of("DWG NO", "SHEET", "SCALE", "CAGE"), t.signals().titleBlockTerms());
    }

    @Test
    void revisionTableWithTwoTitleBlockTermsStaysReal() {
        String revisions = html(new String[]{"REV", "DATE", "DESCRIPTION", "APPROVED"},
                new String[]{"A", "2019-04-02", "Initial release", "J. Smith"});
        TableCandidate t = only(classify(contentList(page(table("", revisions, 100, 300)))));

        assertEquals(List.of("REV", "APPROVED"), t.signals().titleBlockTerms());
        assertEquals(TableCategory.REAL_COMPLETE, t.category());
    }

    @Test
    void oneCellOrOneColumnUncaptionedTableIsLayout() {
        TableClassification c = classify(contentList(
                page(table("", html(new String[]{"Hatch must be secured before the elevator is operated."}), 100, 200)),
                page(table("", html(new String[]{"Step one"}, new String[]{"Step two"}), 400, 600))));

        assertEquals(2, c.tables().size());
        c.tables().forEach(t -> assertEquals(TableCategory.LAYOUT, t.category()));
    }

    // ---------------------------------------------------------------- images

    @Test
    void imageThatStep25DescribedAsATableNeedsFullExtraction() {
        ContentList list = contentList(page(image("", 100, 100, 900, 800), image("", 100, 820, 300, 900)));
        TableClassification c = classify(list, Map.of(
                0, tableImage(0, 0),
                1, new ImageHint(1, "TABLE", true, 0)));

        TableCandidate t = only(c);
        assertEquals(TableCategory.IMAGE_TABLE, t.category());
        assertEquals(TableCandidate.Source.IMAGE_BLOCK, t.source());
        assertEquals(PartStatus.IMAGE_ONLY, t.partsToExtract().getFirst().status());
        assertTrue(c.notes().isEmpty());
    }

    @Test
    void imageTableDoesNotMakeANeighbouringTableADrawing() {
        ContentList list = contentList(page(image("", 50, 50, 950, 500), table("", partsList(4), 550, 900)));
        TableClassification c = classify(list, Map.of(0, tableImage(0, 0)));

        assertEquals(List.of(TableCategory.IMAGE_TABLE, TableCategory.REAL_COMPLETE),
                c.tables().stream().map(TableCandidate::category).toList());
    }

    @Test
    void tableLabelMakesATableImageAnImageTable() {
        // 9708-like case with a label: a table printed as an image, continuing no table before it.
        TableCandidate t = only(classify(contentList(page(image("Table 3-12 Remote PLC Rack Configuration", 100, 100, 900, 800))),
                Map.of(0, tableImage(0, 0))));

        assertEquals(TableCategory.IMAGE_TABLE, t.category());
        assertTrue(t.reasons().getFirst().contains("captioned as a table"), t.reasons().toString());
    }

    @Test
    void figureLabelKeepsATableImageAFigureAndItsLegendADrawing() {
        // Figure 1-26: the vision model called the drawing with its legend a TABLE.
        TableClassification c = classify(contentList(page(
                        image("Figure 1-26 Arrangement of Control Stations (Sheet 2 of 11)", 50, 50, 950, 600),
                        table("", legend(), 650, 900))),
                Map.of(0, tableImage(0, 0)));

        TableCandidate t = only(c);
        assertEquals(TableCategory.DRAWING, t.category(), "rule 6: the image counts as a drawing again");
        assertNotNull(t.figure());
        assertEquals(0, t.figure().elementIndex());
        assertEquals("Figure 1-26 Arrangement of Control Stations (Sheet 2 of 11)", t.figure().caption());
        assertEquals(0, c.summary().categories().get(TableCategory.IMAGE_TABLE));
    }

    @Test
    void figureLabelOnTheSecondCaptionLineIsFound() {
        // MinerU's caption for Figure 1-26 sheet 1: the location line first, then the label.
        ContentList list = contentList(page(imageWithCaptionLines(100, 800,
                "LS1, FR 59 - 64", "Figure 1-26 Arrangement of Control Stations (Sheet 1 of 11)")));

        Caption caption = TableClassifier.figureCaptions(StructureBuilder.build(list, CONVENTIONS)).get(0);
        assertNotNull(caption);
        assertEquals(Caption.Kind.FIGURE, caption.kind());
        assertEquals("1-26", caption.number());
        assertEquals(1, caption.sheet());
        assertTrue(classify(list, Map.of(0, tableImage(0, 0))).tables().isEmpty(), "a figure, not an image table");
    }

    @Test
    void uncaptionedTableImageWithCalloutsIsADrawing() {
        // 9810, Lower Stage UCAP Power Panel Schematic: no caption, 8 callouts.
        TableClassification c = classify(contentList(page(image("", 50, 50, 950, 600), table("", legend(), 650, 900))),
                Map.of(0, tableImage(0, 8)));

        TableCandidate t = only(c);
        assertEquals(TableCategory.DRAWING, t.category());
        assertEquals(0, t.figure().elementIndex());
    }

    @Test
    void continuedPageAsAnImageJoinsItsTable() {
        // Table 2-38 on 2-144, its continued page 2-145 rendered as an image. Elements: table 0,
        // page number 1, image 2, page number 3. The page joins whatever kind step 300 gave it.
        ContentList list = contentList(
                page(table("Table 2-38 Manual Operations Menu Display", partsList(3), 100, 400), pageNumber("2-144")),
                page(image("Table 2-38 Manual Operations Menu Display - Continued", 100, 100, 900, 800), pageNumber("2-145")));

        for (String kind : List.of("TABLE", "SCREENSHOT")) {
            TableClassification c = classify(list, Map.of(2, new ImageHint(2, kind, false, 0)));

            TableCandidate t = only(c);
            assertEquals(TableCategory.REAL_INCOMPLETE, t.category(), kind);
            assertEquals(TableCandidate.Source.TABLE_BLOCK, t.source());
            assertEquals(0, t.elementIndex());
            assertEquals(List.of(0, 2), t.parts().stream().map(TableCandidate.Part::elementIndex).toList());
            assertEquals(List.of("2-144", "2-145"), t.pages());
            assertEquals(List.of(PartStatus.IMAGE_ONLY), t.partsToExtract().stream().map(TableCandidate.Part::status).toList());
            assertTrue(t.reasons().getLast().contains("2-145"), t.reasons().toString());
            assertEquals(1, c.summary().partsToExtract());
            assertEquals(0, c.summary().categories().get(TableCategory.IMAGE_TABLE));
        }
    }

    @Test
    void decorativeImageWithATableLabelJoinsNothing() {
        ContentList list = contentList(
                page(table("Table 2-38 Manual Operations Menu Display", partsList(3), 100, 400)),
                page(image("Table 2-38 Manual Operations Menu Display - Continued", 100, 100, 900, 800)));

        TableCandidate t = only(classify(list, Map.of(1, new ImageHint(1, "ICON_OR_LOGO", true, 0))));
        assertEquals(TableCategory.REAL_COMPLETE, t.category());
    }

    @Test
    void beforeStep25TheResultSaysImageTablesAreMissing() {
        ContentList list = contentList(page(table("Table 1 Values", partsList(2), 100, 300)));
        TableClassification c = TableClassifier.classify(list, StructureBuilder.build(list, CONVENTIONS), Map.of(), false);

        assertEquals(List.of(TableClassifier.NO_IMAGE_HINTS), c.notes());
        assertEquals(0, c.summary().categories().get(TableCategory.IMAGE_TABLE));
    }

    @Test
    void documentWithoutImagesAfterStep25HasNoNote() {
        assertTrue(classify(contentList(page(table("Table 1 Values", partsList(2), 100, 300)))).notes().isEmpty());
    }

    // ---------------------------------------------------------------- probes and totals

    @Test
    void probesAreCountedOnlyForPartsThatNeedExtraction() {
        TableClassification c = classify(contentList(
                page(table("Table 7-8 Door Parts", partsList(3), 100, 900)),
                page(table("", "", 50, 900)),
                page(table("Table 7-9 Other", partsList(3), 100, 400))));

        TableClassification probed = c.withProbes(p -> new PartProbe(TextLayer.OCR, 140, Orientation.VERTICAL, 4, 31, null));

        assertEquals(1, probed.summary().probedParts());
        assertEquals(1, probed.summary().textLayers().get(TextLayer.OCR));
        assertEquals(1, probed.summary().orientations().get(Orientation.VERTICAL));
        assertNull(probed.tables().getFirst().parts().getFirst().probe(), "extracted part is not probed");
        assertNotNull(probed.tables().getFirst().parts().get(1).probe());
        assertNull(probed.tables().get(1).parts().getFirst().probe(), "complete table is not probed");
    }

    @Test
    void summariesAddUp() {
        TableClassification a = classify(contentList(page(table("Table 1 A", partsList(2), 100, 300))));
        TableClassification b = classify(contentList(
                page(table("Table 2 B", partsList(3), 100, 900)), page(table("", "", 50, 900))));

        TableClassification.Summary total = a.summary().plus(b.summary());

        assertEquals(1, total.categories().get(TableCategory.REAL_COMPLETE));
        assertEquals(1, total.categories().get(TableCategory.REAL_INCOMPLETE));
        assertEquals(1, total.partsToExtract());
        assertEquals(TableCategory.values().length, total.categories().size());
    }
}
