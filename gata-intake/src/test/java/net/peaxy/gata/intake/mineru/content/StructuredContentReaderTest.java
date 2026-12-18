package net.peaxy.gata.intake.mineru.content;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * structured_content.json as MinerU 4.4.5 returns it (from its result ZIP), read into the same
 * blocks a content_list_v2.json gives.
 */
class StructuredContentReaderTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static ContentList read(String json) {
        return StructuredContentReader.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)), JSON);
    }

    /** A Word file parsed natively: one page, no boxes, Markdown content. */
    private static final String WORD = """
            {"pages": [{"page_idx": 0, "blocks": [
              {"type": "paragraph_title", "level": 2, "content": "**HP-200 Hydraulic Pump**"},
              {"type": "text", "content": "The HP-200 is a gear pump driven from the accessory gearbox."},
              {"type": "paragraph_title", "level": 3, "content": "**1 Specifications**"},
              {"type": "table", "content": "| Parameter | Value | Unit |\\n| --- | --- | --- |\\n| Rated pressure | 3000 | psi |",
               "captions": [], "footnotes": []},
              {"type": "list", "content": "1. Shut down the APU.\\n2. Remove the cover."},
              {"type": "image", "content": "", "captions": [{"content": "Figure 1 HP-200 pump"}], "footnotes": [],
               "image_source": "images/page_0_image_8.jpg"}
            ]}],
             "metadata": {"file_suffix": "docx", "producer": {"name": "mineru", "version": "4.4.5"}},
             "extensions": {"mineru": {"tier": "flash", "parse_mode": "txt"}}, "is_full_document": true}
            """;

    @Test
    void aWordDocumentReadsAsBlocks() {
        ContentList list = read(WORD);
        assertEquals(ContentList.Origin.MINERU, list.origin());
        assertEquals(1, list.pages().size());
        List<Block> blocks = list.blocks().toList();
        assertEquals(6, blocks.size());

        Block.Title title = assertInstanceOf(Block.Title.class, blocks.get(0));
        assertEquals("HP-200 Hydraulic Pump", title.text().plain());
        assertEquals(2, title.level());
        assertEquals(BBox.NONE, title.ref().bbox());

        Block.Table table = assertInstanceOf(Block.Table.class, blocks.get(3));
        assertEquals("<table><tr><th>Parameter</th><th>Value</th><th>Unit</th></tr>"
                + "<tr><td>Rated pressure</td><td>3000</td><td>psi</td></tr></table>", table.html());
        assertTrue(table.caption().isBlank());

        Block.ListBlock steps = assertInstanceOf(Block.ListBlock.class, blocks.get(4));
        assertEquals(List.of("1. Shut down the APU.", "2. Remove the cover."),
                steps.items().stream().map(RichText::plain).toList());

        Block.Image image = assertInstanceOf(Block.Image.class, blocks.get(5));
        assertEquals("images/page_0_image_8.jpg", image.imagePath());
        assertEquals("Figure 1 HP-200 pump", image.caption().plain());
        assertEquals(List.of(0, 1, 2, 3, 4, 5), blocks.stream().map(b -> b.ref().elementIndex()).toList());
    }

    @Test
    void aPdfsBoxesAreScaledToThePageScaleAndFootersAreFurniture() {
        ContentList list = read("""
                {"pages": [
                  {"page_idx": 0, "blocks": [
                    {"type": "paragraph_title", "bbox": [0.118, 0.071, 0.434, 0.095], "level": 2, "content": "1 HP-200 Hydraulic Pump"},
                    {"type": "footer", "bbox": [0.118, 0.911, 0.154, 0.927], "content": "6-11"}]},
                  {"page_idx": 1, "blocks": [
                    {"type": "text", "bbox": [0.118, 0.116, 0.483, 0.132], "content": "Torque the nuts to 95-110 lb-in."}]}]}
                """);
        List<Block> blocks = list.blocks().toList();
        assertEquals(new BBox(118, 71, 434, 95), blocks.get(0).ref().bbox());
        Block.PageFurniture footer = assertInstanceOf(Block.PageFurniture.class, blocks.get(1));
        assertEquals(Block.FurnitureKind.FOOTER, footer.kind());
        assertEquals("6-11", footer.text().plain());
        assertEquals(1, blocks.get(2).ref().pageIdx());
        assertEquals(2, blocks.get(2).ref().elementIndex()); // numbered across pages
    }

    @Test
    void aDecksSpeakerNotesArePageFootnotes() {
        ContentList list = read("""
                {"pages": [{"page_idx": 0, "blocks": [
                  {"type": "paragraph_title", "level": 2, "content": "Pump picture"},
                  {"type": "image", "content": "pump.png", "captions": [], "footnotes": [], "image_source": "images/page_2_image_1.jpg"},
                  {"type": "page_footnote", "content": "Speaker note: check case drain."}]}]}
                """);
        Block.PageFurniture notes = assertInstanceOf(Block.PageFurniture.class, list.blocks().toList().get(2));
        assertEquals(Block.FurnitureKind.FOOTNOTE, notes.kind());
        assertEquals("Speaker note: check case drain.", notes.text().plain());
    }

    @Test
    void captionLinesStaySeparateSpans() {
        // The structure layer finds "Table 1-47" in the second caption line, as with MinerU 3's spans.
        ContentList list = read("""
                {"pages": [{"page_idx": 0, "blocks": [
                  {"type": "table", "content": "", "captions": [{"content": "Figure 1-12 Actuator"}, {"content": "Table 1-47 Torque"}],
                   "footnotes": [{"content": "NOTE: dry threads"}], "image_source": "images/page_0_table_1.jpg"}]}]}
                """);
        Block.Table t = assertInstanceOf(Block.Table.class, list.blocks().toList().getFirst());
        assertEquals(List.of(new Span.Text("Figure 1-12 Actuator"), new Span.Text("Table 1-47 Torque")), t.caption().spans());
        assertEquals("NOTE: dry threads", t.footnote().plain());
        assertEquals("", t.html()); // only a picture: step 310 reads it from the crop
        assertEquals("images/page_0_table_1.jpg", t.imagePath());
    }

    @Test
    void aMissingPageIsAnEmptyPageSoIndexesMatchPages() {
        ContentList list = read("""
                {"pages": [{"page_idx": 0, "blocks": [{"type": "text", "content": "a"}]},
                           {"page_idx": 2, "blocks": [{"type": "text", "content": "b"}]}]}
                """);
        assertEquals(3, list.pages().size());
        assertEquals(List.of(), list.pages().get(1).blocks());
        assertEquals(2, list.pages().get(2).pageIdx());
    }

    @Test
    void otherTypesAreMappedAndUnknownOnesKept() {
        List<Block> blocks = read("""
                {"pages": [{"page_idx": 0, "blocks": [
                  {"type": "doc_title", "level": 1, "content": "Pump & motor"},
                  {"type": "equation", "content": "$$\\nE = mc^2\\n$$"},
                  {"type": "code", "sub_type": "code", "content": "```bash\\npumpctl test\\n```", "captions": [], "footnotes": []},
                  {"type": "list", "sub_type": "ref_text", "content": "- [1] MIL-STD-38784"},
                  {"type": "header", "content": "TM 1-1520-237-23"},
                  {"type": "hologram", "content": "new in a later MinerU"}]}]}
                """).blocks().toList();
        assertEquals(1, assertInstanceOf(Block.Title.class, blocks.get(0)).level());
        assertEquals("E = mc^2", assertInstanceOf(Block.Equation.class, blocks.get(1)).math());
        Block.Code code = assertInstanceOf(Block.Code.class, blocks.get(2));
        assertEquals("bash", code.language());
        assertEquals("pumpctl test", code.body().plain());
        assertEquals(Block.ListKind.REFERENCE, assertInstanceOf(Block.ListBlock.class, blocks.get(3)).kind());
        assertEquals(Block.FurnitureKind.HEADER, assertInstanceOf(Block.PageFurniture.class, blocks.get(4)).kind());
        Block.Unknown unknown = assertInstanceOf(Block.Unknown.class, blocks.get(5));
        assertEquals("hologram", unknown.type());
        assertEquals("new in a later MinerU", unknown.text().plain());
    }

    @Test
    void theProducerVersionIsReadFromTheMetadata() {
        assertEquals("4.4.5", StructuredContentReader.producerVersion(JSON.readValue(WORD, Object.class)));
        assertNull(StructuredContentReader.producerVersion(JSON.readValue("{\"pages\": []}", Object.class)));
    }

    @Test
    void aFileOfAnotherShapeIsRejected() {
        assertThrows(ContentListException.class, () -> read("[[{\"type\": \"paragraph\"}]]")); // a content_list_v2.json
        assertThrows(ContentListException.class, () -> read("{\"pages\": [{\"page_idx\": 0}]}"));
        assertThrows(ContentListException.class, () -> read("{\"pages\": [{\"page_idx\": 0, \"blocks\": [{\"content\": \"x\"}]}]}"));
        assertThrows(ContentListException.class, () -> read("not json"));
    }
}
