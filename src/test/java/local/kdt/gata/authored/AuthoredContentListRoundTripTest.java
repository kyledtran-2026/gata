package local.kdt.gata.authored;

import local.kdt.gata.authored.text.MarkdownContentList;
import local.kdt.gata.authored.text.PlainTextContentList;
import local.kdt.gata.extraction.profile.BuiltinProfiles;
import local.kdt.gata.extraction.profile.PatternConventions;
import local.kdt.gata.extraction.structure.DocumentConventions;
import local.kdt.gata.extraction.structure.StructureBuilder;
import local.kdt.gata.extraction.structure.StructuredDocument;
import local.kdt.gata.mineru.content.BBox;
import local.kdt.gata.mineru.content.Block;
import local.kdt.gata.mineru.content.ContentList;
import local.kdt.gata.mineru.content.ContentListReader;
import local.kdt.gata.mineru.content.HtmlTable;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** What step 21 writes is a content list the existing reader and structure builder accept. */
class AuthoredContentListRoundTripTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final DocumentConventions GENERIC = new PatternConventions(
            BuiltinProfiles.load(new YAMLMapper()).get(BuiltinProfiles.FALLBACK).profile());

    /** Written as step 21 writes it (one page of JSON) and read back as ContentLists reads it. */
    private static ContentList stored(List<Map<String, Object>> blocks) {
        byte[] bytes = JSON.writeValueAsBytes(List.of(blocks));
        return ContentListReader.read(new ByteArrayInputStream(bytes), JSON, ContentList.Origin.AUTHORED);
    }

    @Test
    void markdownReadsBackAsBlocks() {
        ContentList list = stored(MarkdownContentList.blocks("""
                # Pump P-101

                ## Seals

                | Part | Qty |
                |---|---|
                | A-100 | 2 |

                ```sh
                pumpctl test
                ```

                - Close valve V-1.
                """));

        assertThat(list.pages()).hasSize(1);
        assertThat(list.blocks().toList()).satisfiesExactly(
                b -> assertThat(b).isInstanceOfSatisfying(Block.Title.class, t -> {
                    assertThat(t.text().plain()).isEqualTo("Pump P-101");
                    assertThat(t.level()).isEqualTo(1);
                }),
                b -> assertThat(b).isInstanceOfSatisfying(Block.Title.class, t -> assertThat(t.level()).isEqualTo(2)),
                b -> assertThat(b).isInstanceOfSatisfying(Block.Table.class, t -> {
                    assertThat(HtmlTable.parse(t.html()).rows()).containsExactly(List.of("Part", "Qty"), List.of("A-100", "2"));
                    assertThat(t.imagePath()).isNull(); // nothing for step 26 to read again
                    assertThat(t.caption().isBlank()).isTrue();
                }),
                b -> assertThat(b).isInstanceOfSatisfying(Block.Code.class, c -> {
                    assertThat(c.language()).isEqualTo("sh");
                    assertThat(c.body().plain()).isEqualTo("pumpctl test");
                }),
                b -> assertThat(b).isInstanceOfSatisfying(Block.ListBlock.class,
                        l -> assertThat(l.items()).singleElement().satisfies(i -> assertThat(i.plain()).isEqualTo("Close valve V-1."))));
        assertThat(list.blocks().map(b -> b.ref().bbox())).containsOnly(BBox.NONE);
    }

    @Test
    void aMarkdownDocumentIsTitledAndHasNoPages() {
        StructuredDocument doc = StructureBuilder.build(stored(MarkdownContentList.blocks("# Pump P-101\n\nMount the pump.\n")),
                GENERIC);

        assertThat(doc.title()).isEqualTo("Pump P-101");
        assertThat(doc.paginated()).isFalse();
    }

    @Test
    void preformattedTextHasNoLanguage() {
        ContentList list = stored(PlainTextContentList.blocks("PART      QTY\nA-100     2\n"));

        assertThat(list.blocks().toList()).singleElement()
                .isInstanceOfSatisfying(Block.Code.class, c -> assertThat(c.language()).isNull());
    }
}
