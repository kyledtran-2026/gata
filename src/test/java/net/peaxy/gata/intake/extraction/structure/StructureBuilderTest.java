package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.extraction.profile.PatternConventions;
import net.peaxy.gata.intake.extraction.profile.TestProfiles;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.junit.jupiter.api.Test;

import java.util.List;

import static net.peaxy.gata.intake.mineru.content.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class StructureBuilderTest {

    private static final PatternConventions MIL = TestProfiles.MIL_STD;

    @Test
    void numberedParagraphsBuildTheTreeAndAdmonitionsBindTheirText() {
        ContentList list = contentList(page(
                title("CHAPTER 6"),
                title("6-4. GENERAL PROCEDURES.", 100, 120),
                paragraph("6-4.3 PME Installation. PMEs are provided so personnel can reach components.", 111, 150),
                title("DANGER", 450, 200),
                paragraph("Use proper lifting devices.", 228, 230),
                paragraph("a. Retrieve the desired PME from stowage.", 111, 270),
                header("SG818-SZ-MMM-030"),
                pageNumber("6-12")));

        StructuredDocument doc = StructureBuilder.build(list, MIL);

        Section chapter = doc.root().children().getFirst();
        assertEquals("CHAPTER 6", chapter.heading());
        Section para = chapter.children().getFirst().children().getFirst();
        assertEquals("6-4.3 PME Installation", para.heading());
        assertEquals(List.of(Unit.Prose.class, Unit.Admonition.class, Unit.Prose.class),
                para.units().stream().map(Object::getClass).toList());
        Unit.Admonition danger = (Unit.Admonition) para.units().get(1);
        assertEquals(AdmonitionKind.DANGER, danger.kind());
        assertEquals("Use proper lifting devices.", danger.text());
        assertEquals("6-12", doc.pageLabel(0));
    }

    @Test
    void indentedAdmonitionTakesFollowingParagraphsWithTheSameIndentButNotTheNextStep() {
        ContentList list = contentList(page(
                paragraph("Body text at the margin.", 111, 100),
                title("WARNING", 450, 130),
                paragraph("First warning paragraph.", 228, 160),
                paragraph("Second warning paragraph.", 228, 190),
                paragraph("b. Next step at the margin.", 111, 230)));

        Section root = StructureBuilder.build(list, MIL).root();

        Unit.Admonition w = assertInstanceOf(Unit.Admonition.class, root.units().get(1));
        assertEquals("First warning paragraph.\n\nSecond warning paragraph.", w.text());
        assertEquals("b. Next step at the margin.", assertInstanceOf(Unit.Prose.class, root.units().get(2)).text());
    }

    @Test
    void pageFurnitureIsDroppedButFootnotesStayAsBodyText() {
        ContentList list = contentList(page(
                paragraph("a. Operate elevator to the safe location."),
                header("SG818-SZ-MMM-030"),
                footnote("b. Jog elevator as necessary."),
                footer("Figure FO-45 Platform (Sheet 3 of 11)"),
                pageNumber("iv")));

        List<Unit> units = StructureBuilder.build(list, MIL).root().units();

        assertEquals(2, units.size());
        assertEquals("b. Jog elevator as necessary.", ((Unit.Prose) units.get(1)).text());
    }

    @Test
    void paragraphSplitByAPageBreakIsJoined() {
        ContentList list = contentList(
                page(paragraph("Check the brake blade (wheel should always be rotating when platform")),
                page(paragraph("is moving) including the flush deck location.")));

        Unit.Prose p = assertInstanceOf(Unit.Prose.class, StructureBuilder.build(list, MIL).root().units().getFirst());

        assertEquals("Check the brake blade (wheel should always be rotating when platform is moving) including the flush deck location.", p.text());
        assertEquals(2, p.refs().size());
    }

    @Test
    void emptyContinuationPagesAreMergedWhenTheFirstPartHoldsTooManyRowsForItsBox() {
        String[][] rows = new String[40][];
        for (int r = 0; r < rows.length; r++) {
            rows[r] = new String[]{"P" + r, "Part " + r};
        }
        ContentList list = contentList(
                page(table("Table 7-1 Manufacturers", html(rows), 700, 900)), // 40 rows in 200 units
                page(table("", "", 100, 900)));

        Unit.Table t = assertInstanceOf(Unit.Table.class, StructureBuilder.build(list, MIL).root().units().getFirst());

        assertEquals(Unit.TablePart.Status.MERGED_INTO_FIRST, t.parts().get(1).status());
        assertTrue(t.complete());
    }

    @Test
    void emptyContinuationPagesAreReportedWhenTheFirstPartFitsItsBox() {
        ContentList list = contentList(
                page(table("Table 7-8 Parts", html(new String[]{"Part", "Qty"}, new String[]{"Bolt", "4"}), 100, 900)),
                page(table("", "", 100, 900)));

        StructuredDocument doc = StructureBuilder.build(list, MIL);
        Unit.Table t = assertInstanceOf(Unit.Table.class, doc.root().units().getFirst());

        assertEquals(Unit.TablePart.Status.NOT_EXTRACTED, t.parts().get(1).status());
        assertFalse(t.complete());
        assertEquals(Diagnostic.Code.TABLE_NOT_EXTRACTED, doc.diagnostics().getFirst().code());
    }

    @Test
    void continuedTableWithHtmlIsAppendedWithoutItsRepeatedHeader() {
        ContentList list = contentList(
                page(table("Table 7-3 Index", html(new String[]{"Table", "Title"}, new String[]{"7-4", "Covers"}), 500, 900)),
                page(table("Table 7-3 Index - Continued", html(new String[]{"Table", "Title"}, new String[]{"7-5", "Pins"}), 100, 400)));

        Unit.Table t = assertInstanceOf(Unit.Table.class, StructureBuilder.build(list, MIL).root().units().getFirst());

        assertEquals(3, t.table().rowCount());
        assertEquals(2, t.parts().size());
    }

    @Test
    void captionReadAsATitleLabelsTheFollowingTable() {
        ContentList list = contentList(page(
                title("Table 7-215 OVHD Large Door Wedge"),
                table("", html(new String[]{"Part", "Qty"}), 150, 300)));

        Unit.Table t = assertInstanceOf(Unit.Table.class, StructureBuilder.build(list, MIL).root().units().getFirst());

        assertEquals("7-215", t.caption().number());
    }

    @Test
    void pageLabelsOpenAnAppendixWhoseHeadingWasMissedButIgnoreABoundInManualsOwnLabels() {
        ContentList list = contentList(
                page(paragraph("Appendix J text."), pageNumber("J-1")),
                page(paragraph("More J."), pageNumber("J-2")),
                page(paragraph("Vendor page."), pageNumber("A-12")),
                page(paragraph("Appendix K text."), pageNumber("K-1")),
                page(paragraph("More K."), pageNumber("K-2")),
                page(paragraph("Still K."), pageNumber("K-3")));

        StructuredDocument doc = StructureBuilder.build(list, MIL);

        assertEquals(List.of("APPENDIX J", "APPENDIX K"), doc.root().children().stream().map(Section::heading).toList());
        assertTrue(doc.root().children().getFirst().synthetic());
        assertEquals(3, doc.root().children().getFirst().units().size());
    }

    @Test
    void titleAfterABareChapterLabelCompletesTheChapterHeading() {
        ContentList list = contentList(page(
                title("CHAPTER 6"),
                title("CORRECTIVE MAINTENANCE"),
                title("6-1. INTRODUCTION.")));

        Section chapter = StructureBuilder.build(list, MIL).root().children().getFirst();

        assertEquals("CHAPTER 6 CORRECTIVE MAINTENANCE", chapter.heading());
        assertEquals("6-1 INTRODUCTION", chapter.children().getFirst().heading());
    }

    @Test
    void pageColumnOfAListOfWarningsIsNotAPageLabel() {
        ContentList list = contentList(page(
                paragraph("Caution - precedes"),
                pageNumber("Page 2-302"),
                footer("lxiv")));

        StructuredDocument doc = StructureBuilder.build(list, MIL);

        assertEquals("lxiv", doc.pageLabel(0));
        assertTrue(doc.root().children().isEmpty());
    }

    @Test
    void missedChapterHeadingIsRenamedWhenItIsFoundLater() {
        ContentList list = contentList(
                page(title("CHAPTER 7 PARTS LIST"), pageNumber("7-1")),
                page(paragraph("7-1. SCOPE. This chapter lists parts."), pageNumber("7-2")),
                page(paragraph("More."), pageNumber("7-3")));

        Section chapter = StructureBuilder.build(list, MIL).root().children().getFirst();

        assertEquals("CHAPTER 7 PARTS LIST", chapter.heading());
        assertFalse(chapter.synthetic());
        assertEquals("7-1 SCOPE", chapter.children().getFirst().heading());
    }

    @Test
    void boundInManualNumberingBecomesAnUnnumberedHeading() {
        ContentList list = contentList(page(
                title("APPENDIX D HANDLING EQUIPMENT"),
                paragraph("5-1. INSPECTION. Inspect the hoist before use.")));

        StructuredDocument doc = StructureBuilder.build(list, MIL);
        Section appendix = doc.root().children().getFirst();

        assertEquals("5-1 INSPECTION", appendix.children().getFirst().heading());
        assertEquals(SectionKind.TITLED, appendix.children().getFirst().kind());
        assertEquals(Diagnostic.Code.NUMBERING_OUT_OF_SEQUENCE, doc.diagnostics().getFirst().code());
    }

    @Test
    void foldoutFigureTakesItsTitleFromTheFooter() {
        ContentList list = contentList(page(
                image("", 160, 80, 880, 920),
                footer("Figure FO-45 Platform, LS4 (Sheet 3 of 11)")));

        Unit.Figure f = assertInstanceOf(Unit.Figure.class, StructureBuilder.build(list, MIL).root().units().getFirst());

        assertEquals("FO-45", f.caption().number());
        assertEquals(3, f.caption().sheet());
    }

    @Test
    void tinyUncaptionedImageIsADecorativeCandidate() {
        ContentList list = contentList(page(image("", 140, 260, 190, 285)));

        assertTrue(assertInstanceOf(Unit.Figure.class, StructureBuilder.build(list, MIL).root().units().getFirst()).decorativeCandidate());
    }

    @Test
    void genericDocumentsUseTitlesAndDecimalNumbering() {
        ContentList list = contentList(page(
                title("1 Installation"),
                paragraph("Unpack the unit."),
                title("1.2 Wiring"),
                paragraph("Connect power.")));

        StructuredDocument doc = StructureBuilder.build(list, TestProfiles.GENERIC);

        assertEquals("generic", doc.conventions());
        assertEquals("1.2 Wiring", doc.root().children().getFirst().children().getFirst().heading());
    }
}
