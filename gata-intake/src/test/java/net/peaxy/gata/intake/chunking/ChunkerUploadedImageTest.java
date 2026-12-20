package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.intake.chunking.ChunkSources.StoredImage;
import net.peaxy.gata.intake.chunking.ChunkSources.UploadedImage;
import net.peaxy.gata.intake.embedding.token.EstimatingTokenCounter;
import net.peaxy.gata.intake.embedding.token.TokenCounter;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An uploaded image's chunk: step 300's description, worded as a document's figure, in the root section. */
class ChunkerUploadedImageTest {

    static final TokenCounter TOKENS = EstimatingTokenCounter.INSTANCE;

    static final StoredImage GAUGE = new StoredImage(0, false, "Pressure test",
            "A gauge on the pump outlet manifold.", "0-3000 PSI", List.of("1 gauge", "2 manifold"));

    @Test
    void describedImageIsOneFigureChunkUnderItsFileName() {
        List<ChunkDraft> chunks = Chunker.uploadedImage("pump-gauge", GAUGE, ChunkerTest.SETTINGS, TOKENS);

        assertEquals(1, chunks.size());
        ChunkDraft c = chunks.getFirst();
        assertEquals(ChunkKind.FIGURE, c.kind());
        assertEquals(1, c.ordinal());
        assertEquals("pump-gauge", c.header(), "the file name is the document line; there is no breadcrumb");
        assertEquals(0, c.sectionNo());
        assertEquals("", c.sectionPath());
        assertEquals(List.of(Chunker.UPLOADED_IMAGE_ELEMENT), c.elementIndexes(), "links to the image as DESCRIBES");
        assertEquals(0, c.firstPageIdx());
        assertEquals(0, c.lastPageIdx());
        assertEquals(List.of(), c.pageLabels(), "an image has no pages to cite");
        assertNull(c.tableId());
        assertEquals("""
                Image
                Pressure test. A gauge on the pump outlet manifold.
                Text in the image: 0-3000 PSI
                Callouts: 1 gauge; 2 manifold""", c.text());
        assertEquals(TOKENS.count(c.embedText()), c.tokenCount());
    }

    @Test
    void wordedAsAFigureInsideADocument() {
        ChunkDraft c = Chunker.uploadedImage("pump-gauge", GAUGE, ChunkerTest.SETTINGS, TOKENS).getFirst();
        String documentFigure = Chunker.figureText("Figure 3-5 Pump Pressure Test Connections", GAUGE);

        assertEquals(documentFigure.substring(documentFigure.indexOf('\n')), c.text().substring(c.text().indexOf('\n')),
                "only the first line, caption or 'Image', differs");
    }

    @Test
    void decorativeOrEmptyImageGetsNoChunk() {
        StoredImage logo = new StoredImage(0, true, "Logo", "Company logo.", "", List.of());
        StoredImage empty = new StoredImage(0, false, "Photo", "", "", List.of());

        assertEquals(List.of(), Chunker.uploadedImage("logo", logo, ChunkerTest.SETTINGS, TOKENS));
        assertEquals(List.of(), Chunker.uploadedImage("photo", empty, ChunkerTest.SETTINGS, TOKENS));
    }

    @Test
    void longDescriptionIsSplitAndEveryPartFits() {
        String description = String.join(" ", Collections.nCopies(40, "The relief valve opens at the set pressure."));
        StoredImage schematic = new StoredImage(0, false, "Hydraulic schematic", description, "", List.of());

        List<ChunkDraft> chunks = Chunker.uploadedImage("hydraulic-schematic", schematic, ChunkerTest.SETTINGS, TOKENS);

        assertTrue(chunks.size() > 1, "a description longer than a chunk is split");
        for (int i = 0; i < chunks.size(); i++) {
            ChunkDraft c = chunks.get(i);
            assertEquals(i + 1, c.ordinal());
            assertEquals(ChunkKind.FIGURE, c.kind());
            assertEquals("hydraulic-schematic", c.header());
            assertEquals(List.of(Chunker.UPLOADED_IMAGE_ELEMENT), c.elementIndexes(), "every part brings the picture");
            assertTrue(c.tokenCount() <= ChunkerTest.SETTINGS.maxTokens(), "part " + c.ordinal() + " fits");
        }
    }

    @Test
    void sectionRowsHoldTheRootWithTheImagesChunks() {
        List<ChunkDraft> chunks = Chunker.uploadedImage("pump-gauge", GAUGE, ChunkerTest.SETTINGS, TOKENS);

        List<SectionRows.Row> rows = SectionRows.of(Chunker.uploadedImageDocument(), chunks);

        assertEquals(1, rows.size());
        SectionRows.Row root = rows.getFirst();
        assertEquals(0, root.sectionNo());
        assertNull(root.parentNo());
        assertEquals(1, root.chunks());
        assertEquals(1, root.firstOrdinal());
        assertEquals(1, root.subtreeLast());
        assertNull(root.firstPageIdx(), "no units, so no pages");
    }

    @Test
    void sectionRowsWithoutChunksStillHoldTheRoot() {
        List<SectionRows.Row> rows = SectionRows.of(Chunker.uploadedImageDocument(), List.of());

        assertEquals(1, rows.size());
        assertEquals(0, rows.getFirst().chunks());
        assertNull(rows.getFirst().firstOrdinal());
    }

    @Test
    void noChunkReasonNamesWhatStep25Did() {
        assertNull(new UploadedImage("DESCRIBED", null, GAUGE).noChunkReason());
        assertEquals("step 300 skipped it (TOO_SMALL)", new UploadedImage("SKIPPED", "TOO_SMALL", null).noChunkReason());
        assertTrue(new UploadedImage("FAILED", null, null).noChunkReason().contains("FAILED refresh from step 300"));
        assertEquals("step 300 judged it decorative", new UploadedImage("DESCRIBED", null,
                new StoredImage(0, true, "Logo", "Company logo.", "", List.of())).noChunkReason());
    }
}
