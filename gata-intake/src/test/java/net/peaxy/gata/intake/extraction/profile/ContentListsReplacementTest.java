package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ContentListException;
import net.peaxy.gata.intake.mineru.content.RichText;
import net.peaxy.gata.intake.objectstore.ObjectInfo;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.Optional;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** {@link ContentLists#load} with and without step 205's replacements, against a mocked object store. */
class ContentListsReplacementTest {

    private static final String PREFIX = "peterbilt/manuals/conventional-operators-2017/v1/r1/";
    private static final String CONTENT = PREFIX + "mineru/structured_content.json";
    private static final String REPLACEMENTS = PREFIX + "textlayer/replacements.json";

    private static final String STRUCTURED = """
            {"pages": [{"page_idx": 0, "blocks": [
              {"type": "text", "bbox": [0.363, 0.179, 0.636, 0.384], "content": "I n cold weathe r, fast e ng i n e sta rti ng"}
            ]}]}
            """;

    private ObjectStoreService store;
    private ContentLists contentLists;

    @BeforeEach
    void setUp() {
        store = mock(ObjectStoreService.class);
        contentLists = new ContentLists(store, JsonMapper.builder().build());
        when(store.list(anyString())).thenAnswer(inv -> {
            String prefix = inv.getArgument(0);
            return prefix.equals(PREFIX + "mineru/") ? Stream.of(info(CONTENT)) : Stream.empty();
        });
        when(store.open(CONTENT)).thenAnswer(inv -> new ByteArrayInputStream(STRUCTURED.getBytes(UTF_8)));
    }

    private static ObjectInfo info(String key) {
        return new ObjectInfo(key, 1, null, Instant.parse("2026-12-21T00:00:00Z"));
    }

    private static String firstText(ContentList list) {
        return ((Block.Paragraph) list.pages().getFirst().blocks().getFirst()).text().plain();
    }

    @Test
    void withoutReplacementsMinerusTextIsRead() {
        when(store.head(REPLACEMENTS)).thenReturn(Optional.empty());

        assertThat(firstText(contentLists.load(PREFIX).orElseThrow())).isEqualTo("I n cold weathe r, fast e ng i n e sta rti ng");
    }

    @Test
    void replacementsAreAppliedByLoadAndNotByLoadOriginal() {
        when(store.head(REPLACEMENTS)).thenReturn(Optional.of(info(REPLACEMENTS)));
        when(store.open(REPLACEMENTS)).thenAnswer(inv -> new ByteArrayInputStream("""
                {"version": 1, "source": "PDFBOX", "replacements": [{"elementIndex": 0, "text": "In cold weather, fast engine starting"}]}
                """.getBytes(UTF_8)));

        ContentList loaded = contentLists.load(PREFIX).orElseThrow();
        assertThat(firstText(loaded)).isEqualTo("In cold weather, fast engine starting");
        assertThat(loaded.pages().getFirst().blocks().getFirst().ref().elementIndex()).isZero();
        assertThat(firstText(contentLists.loadOriginal(PREFIX).orElseThrow()))
                .isEqualTo(RichText.of("I n cold weathe r, fast e ng i n e sta rti ng").plain());
    }

    @Test
    void aReplacementsFileOfAnotherVersionStopsTheLoad() {
        when(store.head(REPLACEMENTS)).thenReturn(Optional.of(info(REPLACEMENTS)));
        when(store.open(REPLACEMENTS)).thenAnswer(inv -> new ByteArrayInputStream(
                "{\"version\": 2, \"source\": \"PDFBOX\", \"replacements\": []}".getBytes(UTF_8)));

        assertThatThrownBy(() -> contentLists.load(PREFIX))
                .isInstanceOf(ContentListException.class)
                .hasMessageContaining("reread_text");
    }
}
