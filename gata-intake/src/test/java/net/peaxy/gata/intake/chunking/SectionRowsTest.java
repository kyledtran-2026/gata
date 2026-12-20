package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.intake.chunking.SectionRows.Row;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The section tree as gata_sections rows. */
class SectionRowsTest {

    private static Unit.Prose prose(int page) {
        return new Unit.Prose("Text.", List.of(new ElementRef(page, page * 10, new BBox(100, 100, 900, 120))));
    }

    private static Section numbered(String number, String title, List<Unit> units, Section... children) {
        return new Section(SectionKind.NUMBERED, number, title, number.split("\\.").length + 2, false, units,
                List.of(children));
    }

    /**
     * sections(): 0 root, 1 CHAPTER 6, 2 6-4, 3 6-4.1, 4 6-4.2 (joined into 6-4, no chunks), 5 6-5.
     */
    private static final StructuredDocument DOC = new StructuredDocument("Manual", null, "mil-std",
            new Section(SectionKind.ROOT, null, "", 0, false, List.of(prose(0)), List.of(
                    new Section(SectionKind.CHAPTER, "6", "CHAPTER 6 CORRECTIVE MAINTENANCE", 1, true, List.of(), List.of(
                            numbered("6-4", "General", List.of(prose(10)),
                                    numbered("6-4.1", "Removal", List.of(prose(11), prose(12))),
                                    numbered("6-4.2", "Notes", List.of(prose(13)))),
                            numbered("6-5", "Installation", List.of(prose(14))))))),
            Map.of(), List.of());

    private static ChunkDraft chunk(int ordinal, int sectionNo) {
        return new ChunkDraft(ordinal, ChunkKind.TEXT, sectionNo, "path", "header", "text " + ordinal, 10, 0, 0,
                List.of(), List.of(), null);
    }

    // Front matter, 6-4 (with 6-4.2 joined into it), 6-4.1 in two chunks, a table chunk of 6-4.1, 6-5.
    private static final List<ChunkDraft> CHUNKS = List.of(chunk(1, 0), chunk(2, 2), chunk(3, 3), chunk(4, 3),
            chunk(5, 3), chunk(6, 5));

    @Test
    void everySectionIsARowWithItsParent() {
        List<Row> rows = SectionRows.of(DOC, CHUNKS);

        assertEquals(6, rows.size());
        assertNull(rows.get(0).parentNo());
        assertEquals("", rows.get(0).heading());
        assertEquals(List.of(0, 1, 2, 2, 1),
                rows.subList(1, 6).stream().map(Row::parentNo).toList());
        assertEquals("6-4.1 Removal", rows.get(3).heading());
        assertEquals("CHAPTER 6 CORRECTIVE MAINTENANCE > 6-4 General > 6-4.1 Removal", rows.get(3).path());
        assertEquals(true, rows.get(1).synthetic());
    }

    @Test
    void ownAndSubtreeChunkRanges() {
        List<Row> rows = SectionRows.of(DOC, CHUNKS);

        Row chapter = rows.get(1);
        assertEquals(0, chapter.chunks());
        assertNull(chapter.firstOrdinal());
        assertEquals(Integer.valueOf(2), chapter.subtreeFirst());
        assertEquals(Integer.valueOf(6), chapter.subtreeLast());

        Row general = rows.get(2);
        assertEquals(1, general.chunks());
        assertEquals(Integer.valueOf(2), general.firstOrdinal());
        assertEquals(Integer.valueOf(5), general.subtreeLast());

        Row removal = rows.get(3);
        assertEquals(3, removal.chunks());
        assertEquals(Integer.valueOf(3), removal.firstOrdinal());
        assertEquals(Integer.valueOf(5), removal.lastOrdinal());

        Row joined = rows.get(4);
        assertEquals(0, joined.chunks());
        assertNull(joined.subtreeFirst());

        Row root = rows.get(0);
        assertEquals(Integer.valueOf(1), root.subtreeFirst());
        assertEquals(Integer.valueOf(6), root.subtreeLast());
    }

    @Test
    void pagesCoverTheSubtree() {
        List<Row> rows = SectionRows.of(DOC, CHUNKS);

        assertEquals(Integer.valueOf(10), rows.get(1).firstPageIdx());
        assertEquals(Integer.valueOf(14), rows.get(1).lastPageIdx());
        assertEquals(Integer.valueOf(10), rows.get(2).firstPageIdx());
        assertEquals(Integer.valueOf(13), rows.get(2).lastPageIdx());
        assertEquals(Integer.valueOf(13), rows.get(4).firstPageIdx()); // joined, but it has content
        assertEquals(Integer.valueOf(0), rows.get(0).firstPageIdx());
    }

    @Test
    void aChunkOfAnUnknownSectionIsAnError() {
        assertThrows(IllegalStateException.class, () -> SectionRows.of(DOC, List.of(chunk(1, 9))));
    }
}
