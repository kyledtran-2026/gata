package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.intake.chunking.ChunkDraft;
import net.peaxy.gata.intake.chunking.ChunkSettings;
import net.peaxy.gata.intake.chunking.ChunkSources;
import net.peaxy.gata.intake.chunking.Chunker;
import net.peaxy.gata.intake.embedding.token.EstimatingTokenCounter;
import net.peaxy.gata.intake.embedding.token.TokenCounter;
import net.peaxy.gata.intake.extraction.structure.Caption;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.HtmlTable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The STRUCTURE level is step 400's chunker without stored tables and image descriptions. */
class StructureBaselineTest {

    private static final TokenCounter TOKENS = EstimatingTokenCounter.INSTANCE;
    private static final ChunkSettings SETTINGS = new ChunkSettings(120, 200, 40, 0, Set.of(), 5);
    private static final String LINE = "Peterbilt Trucks Operator's Manual";

    private static ElementRef ref(int element) {
        return new ElementRef(3, element, BBox.NONE);
    }

    /** A section with prose, a table and a captioned figure on page index 3, printed 4-6. */
    private static StructuredDocument document() {
        HtmlTable grid = HtmlTable.of(List.of(List.of("PART", "QTY"), List.of("MS51957-28", "4")));
        Unit.Table table = new Unit.Table(Caption.parse("Table 4-1 Parts"), "", grid,
                List.of(new Unit.TablePart(ref(2), null, Unit.TablePart.Status.EXTRACTED, grid)));
        Unit.Figure figure = new Unit.Figure(Unit.FigureKind.IMAGE, Caption.parse("Figure 4-3 Brake Chamber"), "",
                "images/a.jpg", "", false, ref(3));
        Section brakes = new Section(SectionKind.CHAPTER, null, "CHAPTER 4 BRAKES", 1, false,
                List.of(new Unit.Prose("Drain the air tanks daily.", List.of(ref(1))), table, figure), List.of());
        Section root = new Section(SectionKind.ROOT, null, "", 0, false, List.of(), List.of(brakes));
        return new StructuredDocument("Operator's Manual", null, "test", root, Map.of(3, "4-6"), List.of());
    }

    @Test
    void theDraftsAreTheChunkersWithoutSources() {
        List<ChunkDraft> expected = Chunker.chunk(document(), LINE, ChunkSources.NONE, SETTINGS, TOKENS);

        List<BaselineDraft> drafts = StructureBaseline.chunk(document(), LINE, SETTINGS, TOKENS);

        assertEquals(expected.stream().map(ChunkDraft::embedSha256).toList(),
                drafts.stream().map(BaselineDraft::embedSha256).toList());
        assertEquals(expected.stream().map(ChunkDraft::tokenCount).toList(),
                drafts.stream().map(BaselineDraft::tokenCount).toList());
    }

    @Test
    void aTableIsTheParsersGridAndAFigureItsCaption() {
        List<BaselineDraft> drafts = StructureBaseline.chunk(document(), LINE, SETTINGS, TOKENS);

        assertEquals(1, drafts.size(), "no chunks of their own for the table and the figure");
        BaselineDraft d = drafts.getFirst();
        assertEquals("CHAPTER 4 BRAKES", d.sectionPath());
        assertEquals(LINE + "\nCHAPTER 4 BRAKES", d.header());
        assertTrue(d.text().contains("| MS51957-28 | 4 |"), d.text());
        assertTrue(d.text().endsWith("Figure 4-3 Brake Chamber"), d.text());
        assertEquals(List.of("4-6"), d.pageLabels());
        assertEquals(List.of(1, 2, 3), d.elementIndexes());
    }

    @Test
    void aChunkMadeFromModelOutputIsRefused() {
        ChunkDraft figure = new ChunkDraft(1, ChunkKind.FIGURE, 0, "", LINE, "A gauge on the manifold.", 10, 0, 0,
                List.of(), List.of(), null);

        assertThrows(IllegalArgumentException.class, () -> BaselineDraft.of(figure));
    }
}
