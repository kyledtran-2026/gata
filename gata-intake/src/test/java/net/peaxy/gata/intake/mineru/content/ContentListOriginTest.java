package net.peaxy.gata.intake.mineru.content;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static net.peaxy.gata.intake.mineru.content.ContentList.Origin.AUTHORED;
import static net.peaxy.gata.intake.mineru.content.ContentList.Origin.MINERU;
import static net.peaxy.gata.intake.mineru.content.Fixtures.page;
import static net.peaxy.gata.intake.mineru.content.Fixtures.paragraph;
import static net.peaxy.gata.intake.mineru.content.Fixtures.title;
import static org.assertj.core.api.Assertions.assertThat;

/** The origin of a content list is set by the caller and changes nothing about how the file is read. */
class ContentListOriginTest {

    private static final List<Object> TREE = List.of(
            page(title("Overview"), paragraph("Text.")),
            page(paragraph("More.")));

    @Test
    void minerUUnlessToldOtherwise() {
        assertThat(ContentListReader.fromTree(TREE).origin()).isEqualTo(MINERU);
        assertThat(new ContentList(List.of()).origin()).isEqualTo(MINERU);
        assertThat(new ContentList(List.of()).authored()).isFalse();
    }

    @Test
    void theOriginChangesNothingElse() {
        ContentList mineru = ContentListReader.fromTree(TREE);
        ContentList authored = ContentListReader.fromTree(TREE, AUTHORED);

        assertThat(authored.authored()).isTrue();
        assertThat(authored.pages()).isEqualTo(mineru.pages());
        // Element indexes are the key other steps share, so they must not depend on the origin.
        assertThat(authored.blocks().map(b -> b.ref().elementIndex()).toList()).containsExactly(0, 1, 2);
    }

    @Test
    void readsJsonWithTheGivenOrigin() {
        String json = """
                [[{"type": "paragraph", "content": {"paragraph_content": [{"type": "text", "content": "Hello"}]}}]]
                """;

        ContentList list = ContentListReader.read(new ByteArrayInputStream(json.getBytes(UTF_8)),
                JsonMapper.builder().build(), AUTHORED);

        assertThat(list.origin()).isEqualTo(AUTHORED);
        assertThat(list.blocks().toList()).singleElement()
                .isInstanceOfSatisfying(Block.Paragraph.class, p -> assertThat(p.text().plain()).isEqualTo("Hello"));
        // Step 210 writes no bbox; such a block reads as BBox.NONE, which the layout rules leave alone.
        assertThat(list.blocks().findFirst().orElseThrow().ref().bbox()).isEqualTo(BBox.NONE);
    }
}
