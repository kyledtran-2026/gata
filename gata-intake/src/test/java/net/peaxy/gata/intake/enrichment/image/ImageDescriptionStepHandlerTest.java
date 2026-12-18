package net.peaxy.gata.intake.enrichment.image;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.ingestion.RunRefreshRepository;
import net.peaxy.gata.intake.ingestion.step.ItemCounts;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.StepProgress;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.ingestion.step.Steps;
import net.peaxy.gata.intake.llm.failure.ItemFailureProperties;
import net.peaxy.gata.intake.objectstore.ObjectInfo;
import net.peaxy.gata.intake.objectstore.ObjectNotFoundException;
import net.peaxy.gata.intake.objectstore.ObjectStoreException;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The step with the object store, describer, and repositories mocked. The content list is read
 * through a real {@link ContentLists} over the mocked store, so these tests also cover how step 300
 * finds and reads MinerU 4's {@code structured_content.json}.
 */
class ImageDescriptionStepHandlerTest {

    private static final String PREFIX = "acme-1/manuals-2/router/v1/r1/";
    private static final String MINERU = PREFIX + "mineru/";
    private static final String LIST_KEY = MINERU + "structured_content.json";
    private static final UUID RUN = UUID.randomUUID();

    /**
     * Two different images, and the first one again on a later page (a logo, say), in MinerU 4's
     * Structured Content shape. Element indexes run across pages: heading 0, images 1, 2, and 3.
     * The boxes are large, so no image is an icon and the icon-twin check stays out of the way.
     */
    private static final String STRUCTURED_CONTENT = """
            {"pages": [
              {"page_idx": 0, "blocks": [
                {"type": "paragraph_title", "level": 1, "content": "1 Overview", "bbox": [0.1, 0.05, 0.6, 0.08]},
                {"type": "image", "image_source": "images/a.jpg", "bbox": [0.1, 0.1, 0.9, 0.5],
                 "captions": [{"content": "Figure 1"}], "footnotes": []}]},
              {"page_idx": 1, "blocks": [
                {"type": "image", "image_source": "images/b.jpg", "bbox": [0.1, 0.1, 0.9, 0.5],
                 "captions": [], "footnotes": []}]},
              {"page_idx": 2, "blocks": [
                {"type": "image", "image_source": "images/a.jpg", "bbox": [0.1, 0.1, 0.9, 0.5],
                 "captions": [], "footnotes": []}]}],
             "metadata": {"producer": {"version": "4.4.5"}}}
            """;

    private static final ImageOutcome DESCRIBED = new ImageOutcome.Described(
            new ImageDescription(ImageKind.DIAGRAM, false, "t", "d", "", List.of()), new ImageSize(500, 400), "m", 5);

    /** The defaults from gata.enrichment.image. */
    private static final ImageDescriptionProperties PROPS = new ImageDescriptionProperties(48, 48, 2000, 1, 6144);

    private ObjectStoreService store;
    private ImageDescriber describer;
    private ImageRepository repo;
    private RunRefreshRepository refreshes;
    private ImageDescriptionStepHandler handler;
    private RecordingProgress progress;

    /** Records what the handler reports, so progress can be checked without a database. */
    private static final class RecordingProgress implements StepProgress {
        final AtomicInteger total = new AtomicInteger(-1);
        final AtomicInteger done = new AtomicInteger();
        final AtomicInteger failed = new AtomicInteger();
        final ConcurrentLinkedQueue<String> items = new ConcurrentLinkedQueue<>();

        @Override
        public Tracker start(UUID runId, int step, int count) {
            total.set(count);
            return new Tracker() {
                @Override
                public void done(String item) {
                    done.incrementAndGet();
                    items.add(item);
                }

                @Override
                public void failed(String item) {
                    done.incrementAndGet();
                    failed.incrementAndGet();
                    items.add(item);
                }
            };
        }
    }

    @BeforeEach
    void setUp() {
        store = mock(ObjectStoreService.class);
        describer = mock(ImageDescriber.class);
        repo = mock(ImageRepository.class);
        refreshes = mock(RunRefreshRepository.class);
        progress = new RecordingProgress();
        // A real ContentLists, not a mock: it decides which file is read, and that is part of what
        // step 300 has to get right.
        handler = newHandler(3);

        // What step 200 leaves under mineru/: the archive, Structured Content, and the images.
        // thenAnswer, not thenReturn: each call needs a new stream, as the real store gives.
        stored(MINERU, "result.zip", "structured_content.json", "images/a.jpg", "images/b.jpg");
        when(store.open(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            return new ByteArrayInputStream((key.equals(LIST_KEY) ? STRUCTURED_CONTENT : "img").getBytes(UTF_8));
        });
        when(repo.existing(RUN)).thenReturn(Map.of());
        when(repo.summary(RUN)).thenReturn(Map.of("described", 3L));
        when(refreshes.forRun(RUN)).thenReturn(Refresh.NONE);
        when(describer.model()).thenReturn("m");
    }

    private void stored(String prefix, String... names) {
        when(store.list(prefix)).thenAnswer(inv -> Stream.of(names)
                .map(n -> new ObjectInfo(prefix + n, 1, "etag", Instant.EPOCH)));
    }

    @Test
    void describesEachFileOnceAndCopiesRepeats() {
        when(describer.describe(any(), anyString(), any())).thenReturn(DESCRIBED);

        StepResult result = handler.execute(context("application/pdf"));

        assertThat(result).isInstanceOf(StepResult.Done.class);
        verify(describer, times(2)).describe(any(), eq("image/jpeg"), any());
        verify(repo).saveOutcome(eq(RUN), argThat(e -> e.elementIndex() == 1 && e.imageKey().equals(MINERU + "images/a.jpg")),
                eq(DESCRIBED));
        verify(repo).saveOutcome(eq(RUN), argThat(e -> e.elementIndex() == 2), eq(DESCRIBED));
        verify(repo).copy(eq(RUN), eq(1), argThat(e -> e.elementIndex() == 3 && e.pageIdx() == 2));
        verify(repo).deleteOthers(RUN, List.of(1, 2, 3));
        assertThat(((StepResult.Done) result).details()).containsEntry("files", 2).containsEntry("elements", 3);
        assertThat(((StepResult.Done) result).items()).isEqualTo(ItemCounts.of(3, 3, 0, 0));
        // Two files to describe; the repeat is copied, not counted.
        assertThat(progress.total.get()).isEqualTo(2);
        assertThat(progress.done.get()).isEqualTo(2);
        assertThat(progress.failed.get()).isZero();
        assertThat(progress.items).containsExactlyInAnyOrder("image element 1, page 1 \"Figure 1\"",
                "image element 2, page 2");
    }

    @Test
    void buildsContextFromTheContentList() {
        when(describer.describe(any(), anyString(), any())).thenReturn(DESCRIBED);

        handler.execute(context("application/pdf"));

        ArgumentCaptor<ImageContext> ctx = ArgumentCaptor.forClass(ImageContext.class);
        verify(describer, times(2)).describe(any(), anyString(), ctx.capture());
        ImageContext first = ctx.getAllValues().stream().filter(c -> "Figure 1".equals(c.caption())).findFirst().orElseThrow();
        assertThat(first.documentTitle()).isEqualTo("Router Setup");
        assertThat(first.sectionPath()).isEqualTo("1 Overview");
        assertThat(first.page()).isEqualTo(1);
        assertThat(first.nearbyText()).isEqualTo("1 Overview");
    }

    @Test
    void storesTheBoxOnMinerUsThousandScale() {
        when(describer.describe(any(), anyString(), any())).thenReturn(DESCRIBED);

        handler.execute(context("application/pdf"));

        // Structured Content gives 0..1; gata_images keeps the 0..1000 scale MinerU 3 used, so
        // stored boxes compare across runs and the icon check's page fraction holds.
        verify(repo).saveOutcome(eq(RUN), argThat(e -> e.elementIndex() == 1
                && List.of(100.0, 100.0, 900.0, 500.0).equals(e.bbox())), any());
    }

    @Test
    void keepsResultsFromAnEarlierAttempt() {
        when(repo.existing(RUN)).thenReturn(Map.of(
                1, described("a.jpg", "old-model"),
                2, new ImageRepository.Saved(MINERU + "images/b.jpg", ImageRepository.Status.FAILED, null, null, null)));
        when(describer.describe(any(), anyString(), any())).thenReturn(DESCRIBED);

        handler.execute(context("application/pdf"));

        // Only the FAILED image is tried again; without a refresh, a description from another
        // model is kept. The repeat is still copied from the stored row.
        verify(describer, times(1)).describe(any(), anyString(), any());
        assertThat(progress.total.get()).isEqualTo(1);
        verify(repo).saveOutcome(eq(RUN), argThat(e -> e.elementIndex() == 2), any());
        verify(repo).copy(eq(RUN), eq(1), argThat(e -> e.elementIndex() == 3));
    }

    @Test
    void staleRefreshRedoesDescriptionsOfAnotherModel() {
        when(repo.existing(RUN)).thenReturn(Map.of(
                1, described("a.jpg", "old-model"),
                2, described("b.jpg", "m")));
        when(refreshes.forRun(RUN)).thenReturn(new Refresh(Refresh.Mode.STALE, Instant.now()));
        when(describer.describe(any(), anyString(), any())).thenReturn(DESCRIBED);

        handler.execute(context("application/pdf"));

        // a.jpg was written by another model; b.jpg by the current model and prompt.
        verify(describer, times(1)).describe(any(), anyString(), any());
        verify(repo).saveOutcome(eq(RUN), argThat(e -> e.elementIndex() == 1), any());
        assertThat(progress.total.get()).isEqualTo(1);
    }

    /** The step with {@code maxConsecutiveTimeouts} set, over the shared mocks. */
    private ImageDescriptionStepHandler newHandler(int maxConsecutiveTimeouts) {
        return new ImageDescriptionStepHandler(store, new ContentLists(store, JsonMapper.builder().build()),
                describer, repo, PROPS, progress, refreshes, new ItemFailureProperties(maxConsecutiveTimeouts));
    }

    @Test
    void unavailableModelRetriesTheStep() {
        when(describer.describe(any(), anyString(), any())).thenThrow(new LlmException.Unavailable("down", null));

        StepResult result = handler.execute(context("application/pdf"));

        assertThat(result).isInstanceOf(StepResult.Retry.class);
        assertThat(((StepResult.Retry) result).reason()).contains("down").contains("image element");
        verify(repo, never()).copy(any(), anyInt(), any());
        assertThat(progress.done.get()).as("an image that stops the step is not counted").isZero();
    }

    @Test
    void rejectedImageIsStoredAsFailedAndTheStepContinues() {
        when(describer.describe(any(), anyString(), any()))
                .thenThrow(new LlmException.Rejected("not JSON"))
                .thenReturn(DESCRIBED);

        StepResult result = handler.execute(context("application/pdf"));

        assertThat(result).isInstanceOf(StepResult.Done.class);
        verify(repo).saveFailure(eq(RUN), any(), eq("not JSON"));
        verify(repo).saveOutcome(eq(RUN), any(), eq(DESCRIBED));
        assertThat(progress.done.get()).isEqualTo(2);
        assertThat(progress.failed.get()).isEqualTo(1);
    }

    @Test
    void missingImageFileIsStoredAsFailed() {
        when(store.open(MINERU + "images/b.jpg")).thenThrow(new ObjectNotFoundException("b.jpg"));
        when(describer.describe(any(), anyString(), any())).thenReturn(DESCRIBED);

        StepResult result = handler.execute(context("application/pdf"));

        assertThat(result).isInstanceOf(StepResult.Done.class);
        verify(repo).saveFailure(eq(RUN), argThat(e -> e.elementIndex() == 2), contains("not found"));
        assertThat(progress.failed.get()).isEqualTo(1);
    }

    @Test
    void missingContentListFailsTheRun() {
        // Step 200 left nothing under mineru/, and step 210 nothing under text/.
        stored(MINERU);

        StepResult result = handler.execute(context("application/pdf"));

        assertThat(result).isInstanceOf(StepResult.Fail.class);
        verify(describer, never()).describe(any(), anyString(), any());
    }

    @Test
    void unreadableContentListFailsTheRun() {
        when(store.open(LIST_KEY)).thenAnswer(inv -> new ByteArrayInputStream("not json".getBytes(UTF_8)));

        // A retry reads the same file again, so the run fails at once.
        assertThat(handler.execute(context("application/pdf"))).isInstanceOf(StepResult.Fail.class);
    }

    @Test
    void objectStoreErrorRetriesTheStep() {
        when(store.list(MINERU)).thenThrow(new ObjectStoreException("MinIO down"));

        StepResult result = handler.execute(context("application/pdf"));

        assertThat(result).isInstanceOf(StepResult.Retry.class);
        assertThat(((StepResult.Retry) result).reason()).contains("MinIO down");
    }

    @Test
    void unsafeImagePathIsIgnored() {
        when(store.open(LIST_KEY)).thenAnswer(inv -> new ByteArrayInputStream("""
                {"pages": [{"page_idx": 0, "blocks": [
                  {"type": "image", "image_source": "../../other-run/images/x.jpg"},
                  {"type": "image", "image_source": "images/b.jpg"}]}]}
                """.getBytes(UTF_8)));
        when(describer.describe(any(), anyString(), any())).thenReturn(DESCRIBED);

        handler.execute(context("application/pdf"));

        // The path would leave the run's mineru/ prefix; the other image keeps its own index.
        verify(describer, times(1)).describe(any(), anyString(), any());
        verify(repo).deleteOthers(RUN, List.of(1));
        verify(store, never()).open(argThat(k -> k.contains("other-run")));
    }

    @Test
    void uploadedImageIsDescribedFromTheSource() {
        when(describer.describe(any(), anyString(), any())).thenReturn(DESCRIBED);

        StepResult result = handler.execute(context("image/png"));

        assertThat(result).isInstanceOf(StepResult.Done.class);
        verify(store, never()).list(anyString());
        verify(store, never()).open(LIST_KEY);
        verify(describer).describe(any(), eq("image/png"), argThat(c -> "Router Setup".equals(c.documentTitle())));
        verify(repo).saveOutcome(eq(RUN), argThat(e -> e.elementIndex() == 0 && e.imageKey().endsWith("source/router.png")), any());
    }

    private static ImageRepository.Saved described(String file, String model) {
        return new ImageRepository.Saved(MINERU + "images/" + file, ImageRepository.Status.DESCRIBED, model,
                ImageDescriber.PROMPT_VERSION, Instant.parse("2026-12-01T00:00:00Z"));
    }

    private static String contains(String part) {
        return argThat(s -> s != null && s.contains(part));
    }

    private static RunContext context(String sourceContentType) {
        String ext = sourceContentType.equals("image/png") ? "png" : "pdf";
        return new RunContext(RUN, "worker-1", Steps.DESCRIBE_IMAGES, 1, PREFIX, UUID.randomUUID(), "router", "Router Setup." + ext, ext,
                1, "acme-1/manuals-2/router/v1/source/router." + ext, 1000, sourceContentType, null, null, () -> true);
    }

    @Test
    void oneTimedOutImageIsStoredAsFailedAndTheStepContinues() {
        when(describer.model()).thenReturn("m");
        when(describer.describe(any(), anyString(), any()))
                .thenThrow(new LlmException.TimedOut("no answer within 10m", null))
                .thenReturn(DESCRIBED);

        StepResult result = handler.execute(context("application/pdf"));

        assertThat(result).isInstanceOf(StepResult.Done.class);
        verify(repo).saveOutcome(eq(RUN), any(), argThat(o -> o instanceof ImageOutcome.Failed f
                && f.error().startsWith("Timed out: no answer within 10m") && f.model().equals("m")));
        verify(repo).saveOutcome(eq(RUN), any(), eq(DESCRIBED));
        assertThat(((StepResult.Done) result).details()).containsEntry("timedOut", 1L);
        assertThat(progress.failed.get()).isEqualTo(1);
    }

    @Test
    void theStepReportsTheRunsImagesWithTheFirstError() {
        when(describer.describe(any(), anyString(), any())).thenReturn(DESCRIBED);
        when(repo.summary(RUN)).thenReturn(Map.of("described", 5L, "skipped", 2L, "failed", 1L, "decorative", 1L));
        when(repo.firstError(RUN)).thenReturn("Timed out: no answer within 10m");

        StepResult result = handler.execute(context("application/pdf"));

        assertThat(((StepResult.Done) result).items())
                .isEqualTo(new ItemCounts(8, 5, 1, 2, "Timed out: no answer within 10m"));
    }

    @Test
    void timeoutsInARowRetryTheStepAndNameTheImage() {
        handler = newHandler(1);
        when(describer.describe(any(), anyString(), any()))
                .thenThrow(new LlmException.TimedOut("no answer within 10m", null));

        StepResult result = handler.execute(context("application/pdf"));

        assertThat(result).isInstanceOf(StepResult.Retry.class);
        assertThat(((StepResult.Retry) result).reason()).contains("in a row").contains("image element");
        verify(repo, never()).copy(any(), anyInt(), any());
    }
}
