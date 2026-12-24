package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.intake.embedding.token.EstimatingTokenCounter;
import net.peaxy.gata.intake.embedding.token.TokenCounter;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.RichText;
import net.peaxy.gata.intake.mineru.content.Span;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every test uses the 2.5-characters-a-token estimate, so sizes are predictable without a tokenizer file. */
class SimpleChunkerTest {

    private static final TokenCounter TOKENS = EstimatingTokenCounter.INSTANCE;
    private static final SimpleChunker.Settings SETTINGS = new SimpleChunker.Settings(100, 30);
    private static final String FILE = "brakes.pdf";

    private int next;

    private ElementRef ref(int page) {
        return new ElementRef(page, next++, BBox.NONE);
    }

    private Block.Paragraph paragraph(int page, String text) {
        return new Block.Paragraph(ref(page), RichText.of(text));
    }

    private Block.Title title(int page, String text) {
        return new Block.Title(ref(page), RichText.of(text), 2);
    }

    private Block.Table table(int page, String caption, String html) {
        return new Block.Table(ref(page), null, RichText.of(caption), RichText.EMPTY, html, "simple_table");
    }

    /** One content-list page per page index up to the highest used. */
    private static ContentList list(Block... blocks) {
        int pages = List.of(blocks).stream().mapToInt(b -> b.ref().pageIdx()).max().orElse(0) + 1;
        List<ContentList.Page> out = new ArrayList<>();
        for (int p = 0; p < pages; p++) {
            int page = p;
            out.add(new ContentList.Page(p, List.of(blocks).stream().filter(b -> b.ref().pageIdx() == page).toList()));
        }
        return new ContentList(out);
    }

    private static List<BaselineDraft> chunk(ContentList list) {
        List<BaselineDraft> chunks = SimpleChunker.chunk(list, FILE, page -> "4-" + (page + 1), SETTINGS, TOKENS);
        for (int i = 0; i < chunks.size(); i++) {
            BaselineDraft c = chunks.get(i);
            assertEquals(i + 1, c.ordinal());
            assertEquals(TOKENS.count(c.embedText()), c.tokenCount());
            assertTrue(c.tokenCount() <= SETTINGS.targetTokens(), "chunk " + c.ordinal() + ": " + c.tokenCount());
            assertEquals("", c.sectionPath());
        }
        return chunks;
    }

    /** n sentences of 50 characters, 20 tokens each. */
    private static String sentences(int from, int to) {
        return IntStream.rangeClosed(from, to).mapToObj(i -> "Step %02d checks the brake chamber and the air line.".formatted(i))
                .collect(Collectors.joining(" "));
    }

    @Test
    void blocksAreJoinedInReadingOrderUnderTheFileName() {
        List<BaselineDraft> chunks = chunk(list(title(0, "Air Brakes"), paragraph(0, "Drain the tanks daily.")));

        assertEquals(1, chunks.size());
        assertEquals("Air Brakes\n\nDrain the tanks daily.", chunks.getFirst().text());
        assertEquals("brakes.pdf\n\nAir Brakes\n\nDrain the tanks daily.", chunks.getFirst().embedText());
    }

    @Test
    void pageFurnitureIsLeftOut() {
        List<Block> blocks = new ArrayList<>();
        for (Block.FurnitureKind kind : Block.FurnitureKind.values()) {
            blocks.add(new Block.PageFurniture(ref(0), kind, RichText.of("Y53-6076")));
        }
        blocks.add(paragraph(0, "Drain the tanks daily."));

        List<BaselineDraft> chunks = chunk(list(blocks.toArray(Block[]::new)));

        assertEquals("Drain the tanks daily.", chunks.getFirst().text());
        assertEquals(List.of(5), chunks.getFirst().elementIndexes());
    }

    @Test
    void aHeadingStartsNothing() {
        List<BaselineDraft> chunks = chunk(list(paragraph(0, "Drain the tanks daily."), title(0, "CHAPTER 5 STEERING"),
                paragraph(0, "Grease the king pins.")));

        assertEquals(1, chunks.size(), "text of two chapters in one chunk");
    }

    @Test
    void eachChunkStartsWithTheLastWholeSentencesOfTheOneBefore() {
        List<BaselineDraft> chunks = chunk(list(paragraph(0, sentences(1, 12))));

        assertTrue(chunks.size() > 2);
        for (int i = 1; i < chunks.size(); i++) {
            String before = chunks.get(i - 1).text();
            String last = before.substring(before.lastIndexOf("Step"));
            String text = chunks.get(i).text();
            assertTrue(text.startsWith(last), "chunk " + (i + 1) + " starts with: " + last);
            // 30 tokens hold one sentence of 20, not two.
            assertFalse(text.startsWith(before.substring(before.lastIndexOf("Step", before.lastIndexOf("Step") - 1))));
        }
        assertTrue(chunks.getLast().text().endsWith("Step 12 checks the brake chamber and the air line."));
    }

    @Test
    void withoutOverlapEverySentenceIsInOneChunk() {
        List<BaselineDraft> chunks = SimpleChunker.chunk(list(paragraph(0, sentences(1, 12))), FILE, p -> "",
                new SimpleChunker.Settings(100, 0), TOKENS);

        assertEquals(sentences(1, 12), chunks.stream().map(BaselineDraft::text).collect(Collectors.joining(" ")));
    }

    @Test
    void theOverlapNeverRepeatsAWholeChunk() {
        // The heading alone fills the first chunk, because the row after it does not fit beside it.
        List<BaselineDraft> chunks = chunk(list(title(0, "Torque"), table(0, "", "<table><tr><td>" + "x".repeat(230) + "</td></tr></table>")));

        assertEquals("Torque", chunks.get(0).text());
        assertFalse(chunks.get(1).text().contains("Torque"));
    }

    @Test
    void aTableIsItsRowsAndPartsOnTwoPagesStaySeparate() {
        String html = "<table><tr><td>PART</td><td>QTY</td></tr><tr><td>MS51957-28</td><td>4</td></tr></table>";
        List<BaselineDraft> chunks = chunk(list(table(0, "Table 4-1 Parts", html), table(1, "", html)));

        String part = "| PART | QTY |\n| --- | --- |\n| MS51957-28 | 4 |";
        assertEquals("Table 4-1 Parts\n" + part + "\n\n" + part, chunks.getFirst().text(), "the header row stays repeated");
    }

    @Test
    void aTableTheParserLeftEmptyIsItsCaption() {
        assertEquals("Table 4-2 Torque Values", chunk(list(table(0, "Table 4-2 Torque Values", ""))).getFirst().text());
        assertTrue(chunk(list(table(0, "", ""))).isEmpty());
    }

    @Test
    void anImageIsItsCaptionOnly() {
        RichText caption = new RichText(List.of(new Span.Text("Figure 4-3"), new Span.Text("Brake Chamber")));
        List<BaselineDraft> chunks = chunk(list(
                new Block.Image(ref(0), "images/a.jpg", caption, RichText.EMPTY),
                new Block.Image(ref(0), "images/b.jpg", RichText.EMPTY, RichText.EMPTY)));

        assertEquals(1, chunks.size());
        assertEquals("Figure 4-3 Brake Chamber", chunks.getFirst().text(), "caption lines do not run together");
        assertEquals(List.of(0), chunks.getFirst().elementIndexes());
    }

    @Test
    void listItemsAndContentsEntriesKeepTheirLines() {
        List<BaselineDraft> chunks = chunk(list(
                new Block.IndexBlock(ref(0), List.of(RichText.of("Brakes 4-1"), RichText.of("Steering 5-1"))),
                new Block.ListBlock(ref(0), Block.ListKind.TEXT, List.of(RichText.of("1. Stop."), RichText.of("2. Chock the wheels.")))));

        assertEquals("Brakes 4-1\nSteering 5-1\n\n1. Stop.\n2. Chock the wheels.", chunks.getFirst().text());
    }

    @Test
    void pagesAndElementsCoverTheOverlapToo() {
        List<BaselineDraft> chunks = chunk(list(paragraph(0, sentences(1, 4)), paragraph(1, sentences(5, 8))));

        BaselineDraft second = chunks.get(1);
        assertTrue(second.text().startsWith("Step 04"), second.text());
        assertEquals(0, second.firstPageIdx());
        assertEquals(1, second.lastPageIdx());
        assertEquals(List.of("4-1", "4-2"), second.pageLabels());
        assertEquals(List.of(0, 1), second.elementIndexes());
    }

    @Test
    void aSentenceLongerThanAChunkIsCutAtSpacesAndARunWithoutSpacesAnywhere() {
        String words = "torque ".repeat(100).strip();
        String run = "\uD83D\uDE9A".repeat(200); // a truck: two chars each
        List<BaselineDraft> chunks = chunk(list(paragraph(0, words), paragraph(0, run)));

        List<String> all = chunks.stream().map(BaselineDraft::text).toList();
        assertEquals(100, all.stream().flatMap(t -> t.lines()).flatMap(l -> List.of(l.split(" ")).stream())
                .filter("torque"::equals).count(), "no word cut or lost");
        assertEquals(200, all.stream().flatMapToInt(String::codePoints).filter(c -> c == 0x1F69A).count(),
                "no character cut in two");
    }

    @Test
    void aFileNameLongerThanHalfAChunkIsLeftOut() {
        List<BaselineDraft> chunks = SimpleChunker.chunk(list(paragraph(0, "Drain the tanks daily.")), "x".repeat(200),
                p -> "", SETTINGS, TOKENS);

        assertEquals("", chunks.getFirst().header());
        assertEquals(List.of(), chunks.getFirst().pageLabels(), "a page without a label adds none");
    }

    @Test
    void aNulNeverReachesTheDatabase() {
        assertEquals("Drain daily.", chunk(list(paragraph(0, "Drain\u0000 daily."))).getFirst().text());
    }

    @Test
    void settingsStayWithinTheModelsBudget() {
        BaselineProperties.Simple configured = new BaselineProperties.Simple(400, 60);

        assertEquals(new SimpleChunker.Settings(400, 60), SimpleChunker.Settings.of(configured, 8191));
        assertEquals(new SimpleChunker.Settings(100, 50), SimpleChunker.Settings.of(configured, 100));
        assertThrows(IllegalArgumentException.class, () -> new SimpleChunker.Settings(63, 0));
        assertThrows(IllegalArgumentException.class, () -> new SimpleChunker.Settings(100, 51));
    }

    @Test
    void anEmptyDocumentHasNoChunks() {
        assertTrue(chunk(new ContentList(List.of())).isEmpty());
        assertTrue(chunk(list(paragraph(0, "  "))).isEmpty());
    }
}
