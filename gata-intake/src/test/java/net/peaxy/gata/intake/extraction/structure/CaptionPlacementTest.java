package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.mineru.content.ContentList;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static net.peaxy.gata.intake.mineru.content.Fixtures.block;
import static net.peaxy.gata.intake.mineru.content.Fixtures.contentList;
import static net.peaxy.gata.intake.mineru.content.Fixtures.html;
import static net.peaxy.gata.intake.mineru.content.Fixtures.image;
import static net.peaxy.gata.intake.mineru.content.Fixtures.page;
import static net.peaxy.gata.intake.mineru.content.Fixtures.paragraph;
import static net.peaxy.gata.intake.mineru.content.Fixtures.table;
import static net.peaxy.gata.intake.mineru.content.Fixtures.title;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Captions MinerU put on the wrong block, each case taken from the AWE manuals (SG818-SZ-MMM-010
 * and -040) parsed with table merging off.
 */
class CaptionPlacementTest {

    private static final String GRID = html(
            new String[]{"Feature", "Description"},
            new String[]{"Sizes", "96-in x 80-in"},
            new String[]{"Weight", "2,990 lbs"});

    /** Shared rules only: titles are headings unless captions, labels, or noise; paragraphs are body. */
    private static final DocumentConventions SHARED = new DocumentConventions() {
        @Override
        public String name() {
            return "shared";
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

    private static List<Unit> units(ContentList list) {
        List<Unit> out = new ArrayList<>();
        StructureBuilder.build(list, SHARED).sections().forEach(p -> out.addAll(p.section().units()));
        return out;
    }

    private static List<Unit.Table> tables(ContentList list) {
        return units(list).stream().filter(u -> u instanceof Unit.Table).map(u -> (Unit.Table) u).toList();
    }

    /** A table whose caption is several caption lines, one span each, as MinerU writes table_caption. */
    private static Map<String, Object> tableWithLines(String html, int y0, int y1, String... lines) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("image_source", Map.of("path", "images/t" + y0 + ".jpg"));
        c.put("table_caption", java.util.Arrays.stream(lines).map(l -> Map.of("type", "text", "content", l)).toList());
        c.put("table_footnote", List.of());
        c.put("html", html);
        c.put("table_type", "simple_table");
        c.put("table_nest_level", 1);
        return block("table", c, 100, y0, 900, y1);
    }

    @Test
    void figureCaptionInsideATableCaptionGoesToTheFigureAbove() {
        List<Unit> units = units(contentList(page(
                image("", 110, 110, 830, 790),
                tableWithLines(GRID, 800, 950,
                        "Figure 1-44 Small MHS Door with Powered-Latch (Space View)",
                        "Table 1-12 MHS Door Configuration"))));

        Unit.Figure figure = (Unit.Figure) units.get(0);
        Unit.Table table = (Unit.Table) units.get(1);
        assertEquals("Figure 1-44 Small MHS Door with Powered-Latch (Space View)", figure.caption().text());
        assertEquals("Table 1-12 MHS Door Configuration", table.caption().text());
        assertEquals(Caption.Kind.TABLE, table.caption().kind());
    }

    @Test
    void figureCaptionInsideATableCaptionNamesAnUncaptionedTableAbove() {
        List<Unit.Table> tables = tables(contentList(page(
                table("", GRID, 100, 450),
                tableWithLines(GRID, 540, 750,
                        "Figure 2-49 Typical HMI Touchscreen: LSM Command History",
                        "Table 2-31 LSM Command History Data"))));

        assertEquals(Caption.Kind.FIGURE, tables.get(0).caption().kind(), "the screen read as a grid");
        assertEquals("Table 2-31 LSM Command History Data", tables.get(1).caption().text());
    }

    @Test
    void unlabelledLineBeforeAFigureLabelKeepsTheFigureLabel() {
        Unit.Table table = tables(contentList(page(tableWithLines(GRID, 100, 600,
                "LS2, FR 64 - 70", "Figure 1-26 Arrangement of Control Stations (Sheet 2 of 11)")))).getFirst();

        assertEquals(Caption.Kind.FIGURE, table.caption().kind());
        assertEquals("Figure 1-26 Arrangement of Control Stations (Sheet 2 of 11) LS2, FR 64 - 70", table.caption().text());
    }

    @Test
    void titleLineJoinsTheUnlabelledRestOfTheCaptionAndContinuesTheTable() {
        List<Unit.Table> tables = tables(contentList(
                page(table("Table 2-20 Typical HMI Touchscreen: Platform Devices Screen", GRID, 100, 900)),
                page(title("Table 2-20 Typical HMI Touchscreen: Platform"),
                        table("Devices Screen - Continued", GRID, 146, 857))));

        assertEquals(1, tables.size());
        assertEquals(2, tables.getFirst().parts().size());
    }

    @Test
    void continuedParagraphAboveAnUncaptionedTableJoinsItToTheTable() {
        List<Unit> units = units(contentList(
                page(table("Table 1-75 List of Drawings - Utility Elevator", GRID, 431, 886)),
                page(paragraph("Table 1-75 List of Drawings - Utility Elevator - Continued", 171, 85),
                        table("", GRID, 146, 313))));

        assertEquals(1, units.size(), "no prose left over from the caption line");
        assertEquals(2, ((Unit.Table) units.getFirst()).parts().size());
    }

    @Test
    void continuationPageNamesAnUncaptionedFirstPart() {
        // MinerU read the first page's caption before the figure between it and the table.
        List<Unit.Table> tables = tables(contentList(
                page(table("", GRID, 684, 893)),
                page(table("Table 2-41 Shift Manual Operations Screen - Continued", GRID, 146, 709))));

        assertEquals(1, tables.size());
        assertEquals("Table 2-41 Shift Manual Operations Screen", tables.getFirst().caption().text());
        assertEquals(Caption.Kind.TABLE, tables.getFirst().caption().kind());
    }

    @Test
    void sheetsOfAFigureStaySeparate() {
        List<Unit.Table> tables = tables(contentList(
                page(table("Figure 2-57 WESEEA Status (Sheet 2 of 10)", GRID, 100, 900)),
                page(table("Figure 2-57 WESEEA Status (Sheet 3 of 10)", GRID, 100, 900))));

        assertEquals(2, tables.size());
    }

    @Test
    void figureCaptionLineBelowAnUncaptionedTableNamesIt() {
        List<Unit> units = units(contentList(page(
                table("", GRID, 92, 823),
                paragraph("Figure 2-86 Door Manual Operation Component Identification (Sheet 1 of 2)", 678, 847))));

        assertEquals(1, units.size());
        assertEquals(Caption.Kind.FIGURE, ((Unit.Table) units.getFirst()).caption().kind());
    }

    @Test
    void sentenceCitingAFigureStaysText() {
        List<Unit> units = units(contentList(page(
                table("", GRID, 92, 500),
                paragraph("Figure 2-86 shows the door components.", 52, 520))));

        assertEquals(2, units.size());
        assertTrue(((Unit.Table) units.getFirst()).caption().isEmpty());
    }

    @Test
    void captionLineOnTheNextPageIsNotTaken() {
        List<Unit> units = units(contentList(
                page(paragraph("Figure 2-86 Door Manual Operation Component Identification", 678, 847)),
                page(table("", GRID, 100, 600))));

        assertTrue(units.getFirst() instanceof Unit.Prose, "no table above it on its page");
        assertTrue(((Unit.Table) units.getLast()).caption().isEmpty(), "a caption line is not carried to the next page");
    }
}
