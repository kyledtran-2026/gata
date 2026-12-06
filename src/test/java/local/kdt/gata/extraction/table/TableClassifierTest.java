package local.kdt.gata.extraction.table;

import local.kdt.gata.extraction.structure.DocumentConventions;
import local.kdt.gata.extraction.structure.LineRole;
import local.kdt.gata.extraction.structure.StructureBuilder;
import local.kdt.gata.extraction.structure.TextRules;
import local.kdt.gata.extraction.table.PartProbe.Orientation;
import local.kdt.gata.extraction.table.PartProbe.TextLayer;
import local.kdt.gata.extraction.table.TableCandidate.PartStatus;
import local.kdt.gata.mineru.content.ContentList;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static local.kdt.gata.mineru.content.Fixtures.contentList;
import static local.kdt.gata.mineru.content.Fixtures.footer;
import static local.kdt.gata.mineru.content.Fixtures.html;
import static local.kdt.gata.mineru.content.Fixtures.image;
import static local.kdt.gata.mineru.content.Fixtures.page;
import static local.kdt.gata.mineru.content.Fixtures.pageNumber;
import static local.kdt.gata.mineru.content.Fixtures.table;
import static local.kdt.gata.mineru.content.Fixtures.title;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TableClassifierTest {

    /**
     * Only the rules every profile shares: titles are headings unless they are captions, labels, or
     * noise, and paragraphs are body text. Table classification does not depend on numbering, so
     * the test does not load a profile.
     */
    private static final DocumentConventions CONVENTIONS = new DocumentConventions() {
        @Override
        public String name() {
            return "test";
        }

        @Override
        public LineRole classifyTitle(String text) {
            return TextRules.sharedTitleRules(text).orElseGet(() -> TextRules.titledOrBody(text));
        }

        @Override
        public LineRole classifyParagraph(String text) {
            return TextRules.noise(text).or(() -> TextRules.admonition(text)).orElse(LineRole.BODY);
        }

        @Override
        public @Nullable String chapterKeyOfPageLabel(String pageLabel) {
            return null;
        }

        @Override
        public LineRole.Heading chapterHeading(String chapterKey) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean acceptsNumberPrefix(@Nullable String currentPrefix, String candidatePrefix) {
            return true;
        }
    };

    /** Classified as after step 25, with no image described as anything. */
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

    /** A parts list with a header row and {@code n} data rows. */
    private static String partsList(int n) {
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[]{"PART NUMBER", "NOMENCLATURE", "QTY"});
        for (int i = 1; i <= n; i++) {
            rows.add(new String[]{"1234-" + i, "BOLT, HEX HEAD", String.valueOf(i)});
        }
        return html(rows.toArray(String[][]::new));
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
        TableCandidate t = only(classify(list, Map.of(0, new ImageHint(0, "ICON_OR_LOGO", true))));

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

    @Test
    void imageThatStep25DescribedAsATableNeedsFullExtraction() {
        ContentList list = contentList(page(image("", 100, 100, 900, 800), image("", 100, 820, 300, 900)));
        TableClassification c = classify(list, Map.of(
                0, new ImageHint(0, "TABLE", false),
                1, new ImageHint(1, "TABLE", true)));

        TableCandidate t = only(c);
        assertEquals(TableCategory.IMAGE_TABLE, t.category());
        assertEquals(TableCandidate.Source.IMAGE_BLOCK, t.source());
        assertEquals(PartStatus.IMAGE_ONLY, t.partsToExtract().getFirst().status());
        assertTrue(c.notes().isEmpty());
    }

    @Test
    void imageTableDoesNotMakeANeighbouringTableADrawing() {
        ContentList list = contentList(page(image("", 50, 50, 950, 500), table("", partsList(4), 550, 900)));
        TableClassification c = classify(list, Map.of(0, new ImageHint(0, "TABLE", false)));

        assertEquals(List.of(TableCategory.IMAGE_TABLE, TableCategory.REAL_COMPLETE),
                c.tables().stream().map(TableCandidate::category).toList());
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
