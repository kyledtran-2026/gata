package net.peaxy.gata.intake.enrichment.image;

import net.peaxy.gata.intake.llm.JsonSchema;
import net.peaxy.gata.intake.llm.LlmCallOptions;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.llm.LlmService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit tests with a mocked LlmService: no model server needed. */
class ImageDescriberTest {

    private static final ImageDescription WIRING = new ImageDescription(ImageKind.SCHEMATIC, false,
            " Router rear panel wiring ", "Shows the rear panel connections.", "LAN 1 2 3 4\nWAN",
            List.of("A: WAN port", " ", "B: power jack"));

    private LlmService llm;
    private ImageDescriber describer;

    @BeforeEach
    void setUp() {
        llm = mock(LlmService.class);
        when(llm.visionModel()).thenReturn("test-vision-model");

        describer = new ImageDescriber(llm, new ImageDescriptionProperties(48, 48, 100, 2, 3072));
    }

    @Test
    void smallImageIsSkippedWithoutModelCall() throws IOException {
        ImageOutcome outcome = describer.describe(png(16, 200), "image/png", ImageContext.none());

        assertThat(outcome).isEqualTo(new ImageOutcome.Skipped(ImageOutcome.SkipReason.TOO_SMALL, new ImageSize(16, 200)));
        verify(llm, never()).describeImageJson(anyString(), anyString(), any(), anyString(), any(), any(), any());
    }

    @Test
    void largeImageIsDescribedAndOutputTidied() throws IOException {
        stubModel(WIRING);

        ImageOutcome outcome = describer.describe(png(640, 480), "image/png", ImageContext.none());

        // An exhaustive switch over the sealed interface, as ImageRepository uses it.
        switch (outcome) {
            case ImageOutcome.Described d -> {
                assertThat(d.size()).isEqualTo(new ImageSize(640, 480));
                assertThat(d.model()).isEqualTo("test-vision-model");
                assertThat(d.description().title()).isEqualTo("Router rear panel wiring");
                assertThat(d.description().labels()).containsExactly("A: WAN port", "B: power jack");
            }
            case ImageOutcome.Skipped s -> throw new AssertionError("Unexpected skip: " + s);
            case ImageOutcome.Failed e -> throw new AssertionError("Unexpected failed: " + e);
        }
    }

    @Test
    void unreadableFormatIsStillSentToModel() {
        stubModel(WIRING);

        // Not a format ImageIO knows, so the size is unknown; the model decides.
        ImageOutcome outcome = describer.describe(new byte[]{1, 2, 3, 4}, "image/webp", ImageContext.none());

        assertThat(outcome).isInstanceOf(ImageOutcome.Described.class);
        assertThat(outcome.size()).isNull();
    }

    @Test
    void contextGoesIntoPromptAndLongTextIsCut() throws IOException {
        stubModel(WIRING);
        String nearby = "Connect the cable to the WAN port. ".repeat(10);  // 350 chars, limit is 100

        describer.describe(png(640, 480), "image/png",
                new ImageContext("WNR854T Setup Manual", "2 Installation > 2.1 Cabling", "Figure 2-1", nearby, 12));

        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(llm).describeImageJson(anyString(), prompt.capture(), any(), eq("image/png"), any(),
                eq(ImageDescription.class), any(LlmCallOptions.class));
        assertThat(prompt.getValue())
                .contains("- Document: WNR854T Setup Manual")
                .contains("- Section: 2 Installation > 2.1 Cabling")
                .contains("- Page: 12")
                .contains("- Caption: Figure 2-1")
                .contains(" ...")
                .doesNotContain(nearby.strip());
    }

    @Test
    void missingContextIsMarkedNone() {
        String prompt = describer.userPrompt(new ImageContext(null, " ", null, null, null));

        assertThat(prompt).contains("- Document: (none)").contains("- Section: (none)").contains("- Page: (none)");
    }

    @Test
    void neverMoreModelCallsThanTheLimit() throws Exception {
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        when(llm.describeImageJson(anyString(), anyString(), any(), anyString(), any(JsonSchema.class),
                eq(ImageDescription.class), any(LlmCallOptions.class)))
                .thenAnswer(inv -> {
                    peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
                    Thread.sleep(50);
                    inFlight.decrementAndGet();
                    return WIRING;
                });
        byte[] image = png(640, 480);

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<ImageOutcome>> results = IntStream.range(0, 8)
                    .mapToObj(i -> pool.submit(() -> describer.describe(image, "image/png", ImageContext.none())))
                    .toList();
            for (Future<ImageOutcome> r : results) {
                assertThat(r.get()).isInstanceOf(ImageOutcome.Described.class);
            }
        }
        assertThat(peak.get()).isBetween(1, 2);
    }

    @Test
    void truncateCutsAtSpace() {
        assertThat(ImageDescriber.truncate("alpha beta gamma", 12)).isEqualTo("alpha beta ...");
        assertThat(ImageDescriber.truncate("short", 12)).isEqualTo("short");
        assertThat(ImageDescriber.truncate(null, 12)).isNull();
    }

    @Test
    void modelFailurePropagates() throws IOException {
        when(llm.describeImageJson(anyString(), anyString(), any(), anyString(), any(JsonSchema.class),
                eq(ImageDescription.class), any(LlmCallOptions.class)))
                .thenThrow(new LlmException.Unavailable("down", null));

        assertThatThrownBy(() -> describer.describe(png(640, 480), "image/png", ImageContext.none()))
                .isInstanceOf(LlmException.Unavailable.class);
    }

    @Test
    void schemaListsEveryKindAndRequiresEveryField() {
        assertThat(ImageDescription.SCHEMA.schema().get("required"))
                .isEqualTo(List.of("title", "description", "visibleText", "labels", "kind", "decorative"));
        assertThat(ImageDescription.SCHEMA.schema().toString()).contains("ICON_OR_LOGO", "SCHEMATIC");
    }

    private void stubModel(ImageDescription result) {
        when(llm.describeImageJson(anyString(), anyString(), any(), anyString(), any(JsonSchema.class),
                eq(ImageDescription.class), any(LlmCallOptions.class)))
                .thenReturn(result);
    }

    private static byte[] png(int width, int height) throws IOException {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }
}