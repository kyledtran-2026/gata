package net.peaxy.gata.intake.extraction.textlayer;

import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.RichText;
import net.peaxy.gata.intake.mineru.content.TextReplacements;
import net.peaxy.gata.intake.objectstore.ObjectStoreException;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TextRereadStepHandlerTest {

    private static final String PREFIX = "peterbilt/manuals/conventional-operators-2017/v1/r1/";
    private static final BBox BOX = new BBox(100, 100, 500, 200);
    private static final ContentList LIST = new ContentList(List.of(new ContentList.Page(163, List.of(
            new Block.Paragraph(new ElementRef(163, 2566, BOX), RichText.of("I n cold weathe r, fast e ng i n e sta rti ng")),
            new Block.Title(new ElementRef(163, 2565, BOX), RichText.of("Cold Weather"), 2)))));

    private final JsonMapper json = JsonMapper.builder().build();
    private ContentLists contentLists;
    private ObjectStoreService store;
    private TextRereadStepHandler handler;
    private Map<Integer, String> pdfbox;

    @BeforeEach
    void setUp() {
        contentLists = mock(ContentLists.class);
        store = mock(ObjectStoreService.class);
        pdfbox = Map.of(2566, "In cold weather, fast engine starting", 2565, "Cold Weather");
        handler = new TextRereadStepHandler(contentLists, store, json, pdf -> new TextRereadStepHandler.PdfPages() {
            @Override
            public int pageCount() {
                return 228;
            }

            @Override
            public Map<Integer, String> read(int pageIdx, Map<Integer, BBox> boxes) {
                return pdfbox;
            }

            @Override
            public void close() {
            }
        });
        when(contentLists.loadOriginal(PREFIX)).thenReturn(Optional.of(LIST));
    }

    @Test
    void replacementsAreStoredAfterTheEarlierOnesAreRemoved() throws IOException {
        StepResult result = handler.execute(context("pdf"));

        assertThat(result).isInstanceOf(StepResult.Done.class);
        ArgumentCaptor<byte[]> body = ArgumentCaptor.forClass(byte[].class);
        InOrder order = inOrder(store);
        order.verify(store).deletePrefix(PREFIX + "textlayer/");
        order.verify(store).putBytes(eq(PREFIX + "textlayer/replacements.json"), body.capture(), eq("application/json"));
        TextReplacements stored = json.readValue(body.getValue(), TextReplacements.class);
        assertThat(stored.replacements()).containsExactly(
                new TextReplacements.Replacement(2566, "In cold weather, fast engine starting"));

        Map<String, Object> details = ((StepResult.Done) result).details();
        assertThat(details).containsEntry("pages", 228).containsEntry("blocks", 2).containsEntry("replaced", 1)
                .containsEntry("mineruSpaced", 1).containsEntry("pdfboxSpaced", 0);
        assertThat(details.get("verdicts")).isEqualTo(Map.of("SAME", 1, "SPACING", 1, "DIFFERENT", 0, "EMPTY", 0));
    }

    @Test
    void nothingToReplaceStoresNoFile() {
        pdfbox = Map.of(2566, "I n cold weathe r, fast e ng i n e sta rti ng", 2565, "Cold Weather");

        assertThat(handler.execute(context("pdf"))).isInstanceOf(StepResult.Done.class);
        verify(store).deletePrefix(PREFIX + "textlayer/");
        verify(store, never()).putBytes(anyString(), any(), anyString());
    }

    @Test
    void aSourceThatIsNotAPdfIsLeftAlone() {
        StepResult result = handler.execute(context("docx"));

        assertThat(result).isInstanceOf(StepResult.Done.class);
        verify(store, never()).download(anyString(), any(Path.class));
    }

    @Test
    void withoutMineruOutputTheStepFailsSoTheRunSkipsIt() {
        when(contentLists.loadOriginal(PREFIX)).thenReturn(Optional.empty());

        assertThat(handler.execute(context("pdf"))).isInstanceOf(StepResult.Fail.class);
    }

    @Test
    void anObjectStoreErrorIsRetried() {
        when(store.download(anyString(), any(Path.class))).thenThrow(new ObjectStoreException("MinIO down"));

        StepResult result = handler.execute(context("pdf"));

        assertThat(result).isInstanceOf(StepResult.Retry.class);
        assertThat(((StepResult.Retry) result).reason()).contains("MinIO down");
    }

    @Test
    void anUnreadablePdfFailsTheStep() {
        TextRereadStepHandler broken = new TextRereadStepHandler(contentLists, store, json, pdf -> {
            throw new IOException("Header doesn't contain versioninfo");
        });

        StepResult result = broken.execute(context("pdf"));

        assertThat(result).isInstanceOf(StepResult.Fail.class);
        assertThat(((StepResult.Fail) result).reason()).contains("versioninfo");
    }

    @Test
    void handlesItsOwnStep() {
        assertThat(handler.step()).isEqualTo(Step.REREAD_TEXT);
    }

    private static RunContext context(String ext) {
        return new RunContext(UUID.fromString("0195f0c2-0000-7000-8000-000000000205"), "worker-1", Step.REREAD_TEXT, 1,
                PREFIX, UUID.fromString("0195f0c2-0000-7000-8000-00000000d0c1"), "conventional-operators-2017",
                "1637662017_conventional_operators_manual_2017.pdf", ext, 1, "sources/conventional-operators-2017.pdf",
                4_200_000L, "application/pdf", "job_1", null, () -> true);
    }
}
