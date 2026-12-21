package net.peaxy.gata.intake.mineru.content;

import net.peaxy.gata.intake.mineru.content.TextReplacements.Replacement;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TextReplacementsTest {

    private static final BBox BOX = new BBox(100, 100, 500, 200);

    private static ElementRef ref(int index) {
        return new ElementRef(0, index, BOX);
    }

    private static final ContentList LIST = new ContentList(List.of(new ContentList.Page(0, List.of(
            new Block.Paragraph(ref(0), RichText.of("I n cold weathe r")),
            new Block.Title(ref(1), RichText.of("E ng i ne B lock Heater"), 2),
            new Block.PageFurniture(ref(2), Block.FurnitureKind.PAGE_NUMBER, RichText.of("3 -4 1")),
            new Block.IndexBlock(ref(3), List.of(RichText.of("Contents 4 - 1"))),
            new Block.Paragraph(ref(4), RichText.of("Untouched"))))));

    private static final TextReplacements REPLACEMENTS = new TextReplacements(TextReplacements.VERSION, "PDFBOX", List.of(
            new Replacement(0, "In cold weather"),
            new Replacement(1, "Engine Block Heater"),
            new Replacement(2, "3-41"),
            new Replacement(3, "Contents 4-1")));

    @Test
    void replacedBlocksKeepTheirKindIndexAndBox() {
        ContentList applied = REPLACEMENTS.applyTo(LIST);
        List<Block> blocks = applied.pages().getFirst().blocks();

        assertThat(blocks.get(0)).isEqualTo(new Block.Paragraph(ref(0), RichText.of("In cold weather")));
        assertThat(blocks.get(1)).isEqualTo(new Block.Title(ref(1), RichText.of("Engine Block Heater"), 2));
        assertThat(blocks.get(2)).isEqualTo(new Block.PageFurniture(ref(2), Block.FurnitureKind.PAGE_NUMBER, RichText.of("3-41")));
        assertThat(applied.blockCount()).isEqualTo(LIST.blockCount());
        assertThat(applied.origin()).isEqualTo(LIST.origin());
    }

    @Test
    void anIndexBlockAndBlocksWithoutAReplacementStayAsTheyAre() {
        List<Block> blocks = REPLACEMENTS.applyTo(LIST).pages().getFirst().blocks();

        assertThat(blocks.get(3)).isSameAs(LIST.pages().getFirst().blocks().get(3));
        assertThat(blocks.get(4)).isSameAs(LIST.pages().getFirst().blocks().get(4));
    }

    @Test
    void noReplacementsGiveTheSameList() {
        assertThat(new TextReplacements(TextReplacements.VERSION, "PDFBOX", List.of()).applyTo(LIST)).isSameAs(LIST);
    }

    @Test
    void theFileRoundTripsAndLivesUnderTheRunPrefix() {
        JsonMapper json = JsonMapper.builder().build();
        String written = json.writeValueAsString(REPLACEMENTS);

        assertThat(json.readValue(written, TextReplacements.class)).isEqualTo(REPLACEMENTS);
        assertThat(TextReplacements.key("peterbilt/manuals/operators/v1/r1/"))
                .isEqualTo("peterbilt/manuals/operators/v1/r1/textlayer/replacements.json");
    }
}
