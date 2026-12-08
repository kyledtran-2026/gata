package local.kdt.gata.enrichment.image;

import local.kdt.gata.ingestion.RunRefreshRepository;
import local.kdt.gata.ingestion.step.Refresh;
import local.kdt.gata.ingestion.step.RunContext;
import local.kdt.gata.ingestion.step.StepProgress;
import local.kdt.gata.ingestion.step.StepResult;
import local.kdt.gata.llm.LlmException;
import local.kdt.gata.objectstore.ObjectNotFoundException;
import local.kdt.gata.objectstore.ObjectStoreService;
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

/** The step with the object store, describer, and repositories mocked. */
class ImageDescriptionStepHandlerTest {

    private static final String PREFIX = "acme-1/manuals-2/router/v1/r1/";
    private static final String LIST_KEY = PREFIX + "mineru/router_content_list.json";
    private static final UUID RUN = UUID.randomUUID();

    /** Two different images, and the first one again on a later page (a logo, say). */
    private static final String CONTENT_LIST = """
            [
              {"type": "text", "text": "1 Overview", "text_level": 1, "page_idx": 0},
              {"type": "image", "img_path": "images/a.jpg", "image_caption": ["Figure 1"], "page_idx": 0},
              {"type": "image", "img_path": "images/b.jpg", "page_idx": 1},
              {"type": "image", "img_path": "images/a.jpg", "page_idx": 2}
            ]
            """;

    private static final ImageOutcome DESCRIBED = new ImageOutcome.Described(
            new ImageDescription(ImageKind.DIAGRAM, false, "t", "d", "", List.of()), new ImageSize(500, 400), "m", 5);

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
        handler = new ImageDescriptionStepHandler(store, describer, repo,
                new ImageDescriptionProperties(48, 48, 2000, 2, 3072), progress, refreshes, JsonMapper.builder().build());
        when(store.open(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            return new ByteArrayInputStream((key.equals(LIST_KEY) ? CONTENT_LIST : "img").getBytes(UTF_8));
        });
        when(repo.existing(RUN)).thenReturn(Map.of());
        when(repo.summary(RUN)).thenReturn(Map.of("described", 3L));
        when(refreshes.forRun(RUN)).thenReturn(Refresh.NONE);
        when(describer.model()).thenReturn("m");
    }

    @Test
    void describesEachFileOnceAndCopiesRepeats() {
        when(describer.describe(any(), anyString(), any())).thenReturn(DESCRIBED);

        StepResult result = handler.execute(context("application/pdf"));

        assertThat(result).isInstanceOf(StepResult.Done.class);
        verify(describer, times(2)).describe(any(), eq("image/jpeg"), any());
        verify(repo).saveOutcome(eq(RUN), argThat(e -> e.elementIndex() == 1), eq(DESCRIBED));
        verify(repo).saveOutcome(eq(RUN), argThat(e -> e.elementIndex() == 2), eq(DESCRIBED));
        verify(repo).copy(eq(RUN), eq(1), argThat(e -> e.elementIndex() == 3 && e.pageIdx() == 2));
        verify(repo).deleteOthers(RUN, List.of(1, 2, 3));
        assertThat(((StepResult.Done) result).details()).containsEntry("files", 2).containsEntry("elements", 3);
        // Two files to describe; the repeat is copied, not counted.
        assertThat(progress.total.get()).isEqualTo(2);
        assertThat(progress.done.get()).isEqualTo(2);
        assertThat(progress.failed.get()).isZero();
        assertThat(progress.items).containsExactlyInAnyOrder("element 1, page 1", "element 2, page 2");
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
    void keepsResultsFromAnEarlierAttempt() {
        when(repo.existing(RUN)).thenReturn(Map.of(
                1, described("a.jpg", "old-model"),
                2, new ImageRepository.Saved(PREFIX + "mineru/images/b.jpg", ImageRepository.Status.FAILED, null, null, null)));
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

    @Test
    void unavailableModelRetriesTheStep() {
        when(describer.describe(any(), anyString(), any())).thenThrow(new LlmException.Unavailable("down", null));

        StepResult result = handler.execute(context("application/pdf"));

        assertThat(result).isInstanceOf(StepResult.Retry.class);
        assertThat(((StepResult.Retry) result).reason()).contains("down");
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
        when(store.open(PREFIX + "mineru/images/b.jpg")).thenThrow(new ObjectNotFoundException("b.jpg"));
        when(describer.describe(any(), anyString(), any())).thenReturn(DESCRIBED);

        StepResult result = handler.execute(context("application/pdf"));

        assertThat(result).isInstanceOf(StepResult.Done.class);
        verify(repo).saveFailure(eq(RUN), argThat(e -> e.elementIndex() == 2), contains("not found"));
        assertThat(progress.failed.get()).isEqualTo(1);
    }

    @Test
    void missingContentListFailsTheRun() {
        when(store.open(LIST_KEY)).thenThrow(new ObjectNotFoundException(LIST_KEY));

        assertThat(handler.execute(context("application/pdf"))).isInstanceOf(StepResult.Fail.class);
    }

    @Test
    void uploadedImageIsDescribedFromTheSource() {
        when(describer.describe(any(), anyString(), any())).thenReturn(DESCRIBED);

        StepResult result = handler.execute(context("image/png"));

        assertThat(result).isInstanceOf(StepResult.Done.class);
        verify(store, never()).open(LIST_KEY);
        verify(describer).describe(any(), eq("image/png"), argThat(c -> "Router Setup".equals(c.documentTitle())));
        verify(repo).saveOutcome(eq(RUN), argThat(e -> e.elementIndex() == 0 && e.imageKey().endsWith("source/router.png")), any());
    }

    private static ImageRepository.Saved described(String file, String model) {
        return new ImageRepository.Saved(PREFIX + "mineru/images/" + file, ImageRepository.Status.DESCRIBED, model,
                ImageDescriber.PROMPT_VERSION, Instant.parse("2026-12-01T00:00:00Z"));
    }

    private static String contains(String part) {
        return argThat(s -> s != null && s.contains(part));
    }

    private static RunContext context(String sourceContentType) {
        String ext = sourceContentType.equals("image/png") ? "png" : "pdf";
        return new RunContext(RUN, "worker-1", 25, 1, PREFIX, UUID.randomUUID(), "router", "Router Setup." + ext, ext,
                1, "acme-1/manuals-2/router/v1/source/router." + ext, 1000, sourceContentType, null, null, () -> true);
    }
}
