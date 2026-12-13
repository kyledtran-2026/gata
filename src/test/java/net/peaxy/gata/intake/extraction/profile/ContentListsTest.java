package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.objectstore.ObjectInfo;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The folder a content list is stored in decides its origin. */
class ContentListsTest {

    private static final String RUN = "acme/manuals/pump/v1/r1/";
    private static final String ONE_BLOCK = """
            [[{"type": "paragraph", "content": {"paragraph_content": [{"type": "text", "content": "Hello"}]}}]]
            """;

    // Mockito answers an unstubbed list() with an empty stream, which is "nothing stored".
    private final ObjectStoreService store = mock(ObjectStoreService.class);
    private final ContentLists lists = new ContentLists(store, JsonMapper.builder().build());

    private void stored(String prefix, String... names) {
        // thenAnswer, not thenReturn: each call needs a new stream, as the real store gives.
        when(store.list(prefix)).thenAnswer(i -> Stream.of(names)
                .map(n -> new ObjectInfo(prefix + n, ONE_BLOCK.length(), "etag", Instant.EPOCH)));
        for (String name : names) {
            when(store.open(prefix + name)).thenAnswer(i -> new ByteArrayInputStream(ONE_BLOCK.getBytes(UTF_8)));
        }
    }

    @Test
    void minerUOutputUnderMineru() {
        stored(RUN + "mineru/", "pump_content_list.json", "pump_content_list_v2.json", "result.zip");

        ContentList list = lists.load(RUN).orElseThrow();

        assertThat(list.origin()).isEqualTo(ContentList.Origin.MINERU);
        assertThat(list.blockCount()).isEqualTo(1);
        verify(store, never()).open(RUN + "mineru/pump_content_list.json"); // the older shape is not read
        verify(store, never()).list(RUN + "text/"); // a MinerU run costs one listing
    }

    @Test
    void stepTwentyOneOutputUnderText() {
        stored(RUN + "text/", "pump_content_list_v2.json");

        ContentList list = lists.load(RUN).orElseThrow();

        assertThat(list.origin()).isEqualTo(ContentList.Origin.AUTHORED);
        assertThat(list.blockCount()).isEqualTo(1);
    }

    @Test
    void nothingStored() {
        assertThat(lists.load(RUN)).isEmpty();
    }
}
