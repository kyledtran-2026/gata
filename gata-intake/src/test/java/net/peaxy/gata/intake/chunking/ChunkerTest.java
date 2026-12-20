package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.intake.chunking.ChunkSources.StoredImage;
import net.peaxy.gata.intake.chunking.ChunkSources.StoredTable;
import net.peaxy.gata.intake.embedding.token.EstimatingTokenCounter;
import net.peaxy.gata.intake.embedding.token.TokenCounter;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfile.Exclusion;
import net.peaxy.gata.intake.extraction.structure.Caption;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.extraction.table.NormalizedTable;
import net.peaxy.gata.intake.extraction.table.TableCategory;
import net.peaxy.gata.intake.extraction.table.TableDescription;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static net.peaxy.gata.intake.chunking.Docs.chapter;
import static net.peaxy.gata.intake.chunking.Docs.doc;
import static net.peaxy.gata.intake.chunking.Docs.section;
import static net.peaxy.gata.intake.chunking.Docs.sentences;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every test uses the 2.5-characters-a-token estimate, so sizes are predictable without a tokenizer file. */
class ChunkerTest {

    static final TokenCounter TOKENS = EstimatingTokenCounter.INSTANCE;
    static final ChunkSettings SETTINGS = new ChunkSettings(120, 200, 40, 0,
            Set.of(Exclusion.NAVIGATION, Exclusion.DECORATIVE_IMAGES), 5);

    static List<ChunkDraft> chunk(StructuredDocument d) {
        return chunk(d, ChunkSources.NONE, SETTINGS);
    }

    static List<ChunkDraft> chunk(StructuredDocument d, ChunkSources sources, ChunkSettings settings) {
        List<ChunkDraft> chunks = Chunker.chunk(d, "TM-4410 Lift Manual", sources, settings, TOKENS);
        for (int i = 0; i < chunks.size(); i++) {
            ChunkDraft c = chunks.get(i);
            assertEquals(i + 1, c.ordinal(), "ordinals count up from 1");
            assertTrue(c.tokenCount() <= settings.maxTokens(), "chunk " + c.ordinal() + " has " + c.tokenCount() + " tokens");
            assertEquals(TOKENS.count(c.embedText()), c.tokenCount());
        }
        return chunks;
    }

    @Test
    void admonitionStaysWithTheStepItQualifies() {
        Docs d = new Docs();
        StructuredDocument doc = doc(List.of(), chapter("CHAPTER 6 REPAIR", List.of(
                d.prose(4, sentences("Step", 3)),
                d.warning(4, "Support the platform before removing the hinge bolts."),
                d.prose(4, "4. Remove the four hinge bolts."),
                d.prose(5, sentences("After", 3)))));
        List<ChunkDraft> chunks = chunk(doc);
        ChunkDraft withWarning = chunks.stream().filter(c -> c.text().contains("WARNING")).findFirst().orElseThrow();
        assertTrue(withWarning.text().contains("> **WARNING:** Support the platform"));
        assertTrue(withWarning.text().contains("4. Remove the four hinge bolts."), "the step is in the warning's chunk");
        assertTrue(chunks.stream().noneMatch(c -> c.text().strip().endsWith("hinge bolts.") && !c.text().contains("4. Remove")),
                "no chunk ends on the warning alone");
    }

    @Test
    void leadInStaysWithItsList() {
        Docs d = new Docs();
        StructuredDocument doc = doc(List.of(), chapter("CHAPTER 4 SERVICE", List.of(
                d.prose(1, sentences("Intro", 3)),
                d.prose(1, "Gather the following tools:"),
                d.list(1, "Torque wrench, 0-150 in-lb", "Safety stands (2)", "Drain pan, 4 gal"))));
        ChunkDraft c = chunk(doc).stream().filter(x -> x.text().contains("following tools")).findFirst().orElseThrow();
        assertTrue(c.text().contains("Gather the following tools:\n\n- Torque wrench"));
    }

    @Test
    void sectionsAreBoundariesAndHeadersCarryTheBreadcrumb() {
        Docs d = new Docs();
        StructuredDocument doc = doc(List.of(), chapter("CHAPTER 6 REPAIR", List.of(),
                section("6-4", "Hinge", 2, List.of(d.prose(4, sentences("Hinge", 3)))),
                section("6-5", "Pump", 2, List.of(d.prose(5, sentences("Pump", 3))))));
        List<ChunkDraft> chunks = chunk(doc);
        assertEquals(2, chunks.size());
        assertEquals("TM-4410 Lift Manual\nCHAPTER 6 REPAIR > 6-4 Hinge", chunks.get(0).header());
        assertEquals("CHAPTER 6 REPAIR > 6-5 Pump", chunks.get(1).sectionPath());
        assertTrue(!chunks.get(0).text().contains("Pump"));
        List<StructuredDocument.SectionPath> sections = doc.sections();
        for (ChunkDraft c : chunks) {
            assertEquals(c.sectionPath(), sections.get(c.sectionNo()).breadcrumb(), "section_no indexes sections()");
        }
        assertEquals(List.of("6-11"), chunks.get(0).pageLabels());
    }

    @Test
    void smallLeafSectionsAreJoinedUnderTheirParent() {
        Docs d = new Docs();
        StructuredDocument doc = doc(List.of(), chapter("CHAPTER 4 SERVICE", List.of(),
                section("4-1", "Lubrication", 2, List.of(d.prose(1, "Lubricate the hinge pins every 90 days."))),
                section("4-2", "Cleaning", 2, List.of(d.prose(1, "Wipe the platform weekly."))),
                section("4-3", "Inspection", 2, List.of(d.prose(1, "Inspect the welds monthly.")))));
        List<ChunkDraft> chunks = chunk(doc);
        assertEquals(1, chunks.size());
        ChunkDraft c = chunks.getFirst();
        assertEquals("CHAPTER 4 SERVICE", c.sectionPath());
        assertEquals(1, c.sectionNo(), "the parent's section_no");
        assertTrue(c.text().startsWith("4-1 Lubrication\n\nLubricate the hinge pins"));
        assertTrue(c.text().contains("4-3 Inspection\n\nInspect the welds monthly."));
    }

    @Test
    void oversizedProseIsSplitWithOverlapAndNeverExceedsMax() {
        Docs d = new Docs();
        StructuredDocument doc = doc(List.of(), chapter("CHAPTER 3 TROUBLESHOOTING", List.of(d.prose(2, sentences("Case", 30)))));
        ChunkSettings withOverlap = new ChunkSettings(120, 200, 40, 30, Set.of(), 5);
        List<ChunkDraft> chunks = chunk(doc, ChunkSources.NONE, withOverlap);
        assertTrue(chunks.size() >= 4, "split into " + chunks.size());
        String firstEnd = chunks.get(0).text().substring(chunks.get(0).text().lastIndexOf("Case"));
        assertTrue(chunks.get(1).text().startsWith(firstEnd), "part 2 repeats the end of part 1");
        assertTrue(chunks.getLast().text().contains("Case 30 checks"));
    }

    @Test
    void smallTableStaysInlineAndLargeTableGetsItsOwnChunks() {
        Docs d = new Docs();
        Unit.Table small = table(d, 4);
        Unit.Table large = table(d, 4);
        StoredTable smallStored = stored(small, "Table 7-1 Fasteners", 3, true);
        StoredTable largeStored = stored(large, "Table 7-8 Platform Parts", 40, true);
        ChunkSources sources = new ChunkSources(
                Map.of(smallStored.elementIndex(), smallStored, largeStored.elementIndex(), largeStored), Map.of());
        StructuredDocument doc = doc(List.of(), chapter("CHAPTER 7 PARTS", List.of(
                d.prose(4, "The fasteners are listed below."), small, d.prose(4, "The platform parts follow."), large)));
        List<ChunkDraft> chunks = chunk(doc, sources, new ChunkSettings(400, 600, 40, 0, Set.of(), 5));

        ChunkDraft text = chunks.getFirst();
        assertEquals(ChunkKind.TEXT, text.kind());
        assertTrue(text.text().contains("| PART NUMBER | DESCRIPTION |"), "small table inline");
        assertTrue(text.text().contains("[Table 7-8 Platform Parts: 40 rows, in the table chunks that follow]"));
        List<ChunkKind> after = chunks.stream().skip(1).map(ChunkDraft::kind).toList();
        assertEquals(ChunkKind.TABLE_DESCRIPTION, after.get(0), "small table's description");
        assertEquals(ChunkKind.TABLE_DESCRIPTION, after.get(1), "large table's description");
        assertTrue(after.subList(2, after.size()).stream().allMatch(k -> k == ChunkKind.TABLE_ROWS));
        ChunkDraft rows = chunks.getLast();
        assertEquals(largeStored.id(), rows.tableId());
        assertEquals("TM-4410 Lift Manual", rows.header(), "table chunks carry the document line only");
        assertTrue(rows.text().startsWith("Table 7-8 Platform Parts (rows "));
        int rowTotal = chunks.stream().filter(c -> c.kind() == ChunkKind.TABLE_ROWS)
                .mapToInt(c -> (int) c.text().lines().filter(l -> l.startsWith("PART NUMBER:")).count()).sum();
        assertEquals(40, rowTotal, "every row in exactly one row chunk");
    }

    @Test
    void describedFigureGetsAChunkAndDecorativeImagesAreDropped() {
        Docs d = new Docs();
        Unit.Figure figure = new Unit.Figure(Unit.FigureKind.IMAGE, Caption.parse("Figure 3-5 Pump Pressure Test Connections"),
                "", "images/a.jpg", "", false, d.ref(2));
        Unit.Figure icon = new Unit.Figure(Unit.FigureKind.IMAGE, Caption.NONE, "", "images/b.jpg", "", true, d.ref(2));
        ChunkSources sources = new ChunkSources(Map.of(), Map.of(
                figure.ref().elementIndex(), new StoredImage(figure.ref().elementIndex(), false, "Pressure test",
                        "A gauge on the pump outlet manifold.", "0-3000 PSI", List.of("1 gauge", "2 manifold"))));
        StructuredDocument doc = doc(List.of(), chapter("CHAPTER 3 TROUBLESHOOTING", List.of(
                d.prose(2, "Connect the gauge as shown."), figure, icon)));
        List<ChunkDraft> chunks = chunk(doc, sources, SETTINGS);
        assertEquals(List.of(ChunkKind.TEXT, ChunkKind.FIGURE), chunks.stream().map(ChunkDraft::kind).toList());
        assertTrue(chunks.get(0).text().endsWith("Figure 3-5 Pump Pressure Test Connections"), "caption stays in the text");
        assertEquals("""
                Figure 3-5 Pump Pressure Test Connections
                Pressure test. A gauge on the pump outlet manifold.
                Text in the image: 0-3000 PSI
                Callouts: 1 gauge; 2 manifold""", chunks.get(1).text());
        assertEquals("TM-4410 Lift Manual\nCHAPTER 3 TROUBLESHOOTING", chunks.get(1).header());
    }

    @Test
    void contentBeforeTheFirstHeadingHasTheDocumentLineOnly() {
        Docs d = new Docs();
        StructuredDocument doc = doc(List.of(d.prose(0, "This manual covers the hydraulic lift.")));
        ChunkDraft c = chunk(doc).getFirst();
        assertEquals("TM-4410 Lift Manual", c.header());
        assertEquals("", c.sectionPath());
        assertEquals(0, c.sectionNo());
    }

    static Unit.Table table(Docs d, int page) {
        return new Unit.Table(Caption.NONE, "", null, List.of(new Unit.TablePart(d.ref(page), null,
                Unit.TablePart.Status.EXTRACTED, null)));
    }

    static StoredTable stored(Unit.Table t, String caption, int rows, boolean described) {
        List<NormalizedTable.Row> grid = new ArrayList<>();
        for (int i = 1; i <= rows; i++) {
            grid.add(new NormalizedTable.Row(i, List.of("MS51957-" + i, "SCREW, MACHINE, PAN HEAD " + i), 4));
        }
        TableDescription description = described ? new TableDescription(TableDescription.Kind.PARTS_LIST, "Parts",
                "Lists the parts.", "Screws and washers.", List.of(), List.of()) : null;
        int element = t.refs().getFirst().elementIndex();
        return new StoredTable(UUID.randomUUID(), element, List.of(element), TableCategory.REAL_COMPLETE, null, caption,
                "CHAPTER 7 PARTS", 4, 4, List.of("6-11"), null, List.of("PART NUMBER", "DESCRIPTION"), List.of(),
                List.of(), grid, false, null, description);
    }
}