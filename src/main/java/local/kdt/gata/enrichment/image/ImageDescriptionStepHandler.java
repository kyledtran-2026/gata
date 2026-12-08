package local.kdt.gata.enrichment.image;

import local.kdt.gata.common.util.ContentTypeUtil;
import local.kdt.gata.common.util.FileNames;
import local.kdt.gata.ingestion.RunRefreshRepository;
import local.kdt.gata.ingestion.step.Refresh;
import local.kdt.gata.ingestion.step.RunContext;
import local.kdt.gata.ingestion.step.StepHandler;
import local.kdt.gata.ingestion.step.StepProgress;
import local.kdt.gata.ingestion.step.StepResult;
import local.kdt.gata.llm.LlmException;
import local.kdt.gata.mineru.MineruContentList;
import local.kdt.gata.objectstore.ObjectKeys;
import local.kdt.gata.objectstore.ObjectNotFoundException;
import local.kdt.gata.objectstore.ObjectStoreException;
import local.kdt.gata.objectstore.ObjectStoreService;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Step 25: describe every image of the run with the vision model and store the results in
 * gata_images.
 *
 * <p>Images come from the MinerU content list, which gives each image its caption, page, bounding
 * box and the text around it. When the upload itself is an image (png, jpg), there is no MinerU
 * output and the source file is described as element 0.
 *
 * <p><b>Concurrency.</b> All images of the run are started at once, each on its own virtual thread.
 * The real limit is in {@link ImageDescriber}: one fair semaphore per instance
 * (gata.enrichment.image.max-concurrent-calls) shared by every run, so the vision server sees a
 * steady number of requests and images wait in arrival order. How many runs do this step at the
 * same time is set by gata.worker.concurrency."25", as for every step.
 *
 * <p><b>Progress.</b> The number of image files to describe in this attempt is recorded when the
 * attempt starts, and each finished image (described, skipped as too small, or failed) counts one,
 * through {@link StepProgress}; the gata_step_progress view shows the counts and a rough time
 * remaining. Repeats of an image file and twins of an icon copy their result in SQL and are not
 * counted.
 *
 * <p><b>Repeated icons.</b> MinerU names image files by content, so an image used on many pages is
 * one file, described once. A warning sign printed on 120 pages is 120 crops, though, each a file
 * of its own. Small images (at most {@value #ICON_MAX_PAGE_FRACTION} of the page) are therefore
 * compared by {@link ImageFingerprint}, and each one that matches an earlier one is its twin and
 * copies that one's result. Large images are always described, because two sheets of a drawing
 * can look alike at a fingerprint's resolution.
 *
 * <p><b>Re-running.</b> Each result is saved as soon as its image is done. A later attempt keeps
 * rows that are DESCRIBED or SKIPPED for the same image file, and processes only FAILED and missing
 * ones. After a refresh of the run ({@link Refresh}) it also redoes DESCRIBED rows the refresh
 * marks as outdated: written by another model or prompt version (STALE), or before the refresh
 * was requested (ALL). That differs from steps that delete their rows first: here every row is a model call worth
 * keeping, and the input (the run's MinerU output) does not change between attempts.
 *
 * <p><b>Errors.</b> A model server that is down, or an object store error, stops the step with
 * Retry; whatever finished is kept. A problem with one image (unusable model answer, image too
 * large, file missing) is stored as a FAILED row and the step continues, so one bad image does not
 * stop the document. FAILED images are tried again whenever the step runs again (a retrigger or a
 * new run), and a refresh in FAILED mode redoes only them.
 */
@Component
public class ImageDescriptionStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ImageDescriptionStepHandler.class);

    static final int STEP_ID = 25;
    /** Images up to this share of the page (MinerU's 0..1000 scale) are compared by fingerprint. */
    static final double ICON_MAX_PAGE_FRACTION = 0.025;

    private final ObjectStoreService store;
    private final ImageDescriber describer;
    private final ImageRepository images;
    private final ImageDescriptionProperties props;
    private final StepProgress progress;
    private final RunRefreshRepository refreshes;
    private final JsonMapper json;

    public ImageDescriptionStepHandler(ObjectStoreService store, ImageDescriber describer, ImageRepository images,
                                       ImageDescriptionProperties props, StepProgress progress,
                                       RunRefreshRepository refreshes, JsonMapper json) {
        this.store = store;
        this.describer = describer;
        this.images = images;
        this.props = props;
        this.progress = progress;
        this.refreshes = refreshes;
        this.json = json;
    }

    @Override
    public int stepId() {
        return STEP_ID;
    }

    @Override
    public StepResult execute(RunContext ctx) {
        long start = System.nanoTime();
        List<ImageElement> elements;
        try {
            elements = elements(ctx);
        } catch (ObjectNotFoundException e) {
            // Step 20 finished, so its output must exist. Retrying will not make it appear.
            return StepResult.fail("MinerU content list not found: " + e.getMessage());
        } catch (JacksonException e) {
            return StepResult.fail("MinerU content list is not readable: " + e.getOriginalMessage());
        } catch (ObjectStoreException | IOException e) {
            return StepResult.retry("Reading the MinerU content list failed: " + e.getMessage());
        }

        Map<Integer, ImageRepository.Saved> saved = images.existing(ctx.runId());
        images.deleteOthers(ctx.runId(), elements.stream().map(ImageElement::elementIndex).toList());

        // MinerU names image files by their content, so a logo on every page is one file used many
        // times. The first element using a file is processed; the rest copy its result.
        Map<String, ImageElement> firstByKey = new LinkedHashMap<>();
        List<ImageElement> repeats = new ArrayList<>();
        for (ImageElement e : elements) {
            if (firstByKey.putIfAbsent(e.imageKey(), e) != null) {
                repeats.add(e);
            }
        }
        Map<ImageElement, ImageElement> twins;
        try {
            twins = iconTwins(firstByKey.values());
        } catch (ObjectStoreException e) {
            return StepResult.retry("Reading images failed: " + e.getMessage());
        }
        Refresh refresh = refreshes.forRun(ctx.runId());
        String model = describer.model();
        List<ImageElement> todo = firstByKey.values().stream()
                .filter(e -> !twins.containsKey(e))
                .filter(e -> !alreadyDone(saved.get(e.elementIndex()), e, refresh, model))
                .toList();
        LOG.info("Run {}: {} image elements, {} files, {} icon twins, {} to describe (refresh {})", ctx.runId(),
                elements.size(), firstByKey.size(), twins.size(), todo.size(), refresh.mode());

        StepProgress.Tracker tracker = progress.start(ctx.runId(), STEP_ID, todo.size());
        StepResult stopped = describeAll(ctx, todo, tracker);
        if (stopped != null) {
            return stopped;
        }
        // Twins first: a repeat of a twin's file copies the twin's row.
        twins.forEach((twin, original) -> images.copy(ctx.runId(), original.elementIndex(), twin));
        for (ImageElement repeat : repeats) {
            images.copy(ctx.runId(), firstByKey.get(repeat.imageKey()).elementIndex(), repeat);
        }

        Map<String, Object> details = new LinkedHashMap<>(images.summary(ctx.runId()));
        details.put("elements", elements.size());
        details.put("files", firstByKey.size());
        details.put("iconTwins", twins.size());
        details.put("describedThisAttempt", todo.size());
        details.put("durationMs", (System.nanoTime() - start) / 1_000_000);
        return StepResult.done(details);
    }

    // ---------------------------------------------------------------- describing

    /**
     * Describes the images concurrently and waits for all of them.
     *
     * @return null when every image has a stored result; otherwise the Retry that stops the step
     */
    private @Nullable StepResult describeAll(RunContext ctx, List<ImageElement> todo, StepProgress.Tracker tracker) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(todo.size());
            for (ImageElement e : todo) {
                futures.add(pool.submit(() -> {
                    describeOne(ctx, e, tracker);
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (ExecutionException ee) {
                    // Stop the remaining images; they would hit the same problem. Closing the pool
                    // interrupts them, and what already finished stays stored for the next attempt.
                    pool.shutdownNow();
                    return switch (ee.getCause()) {
                        case LlmException.Unavailable u -> StepResult.retry("Vision model unavailable: " + u.getMessage());
                        case ObjectStoreException s -> StepResult.retry("Object store error: " + s.getMessage());
                        case CancellationException c -> throw c;
                        case RuntimeException r -> throw r;
                        case Throwable t -> StepResult.retry(t.toString());
                    };
                } catch (InterruptedException ie) {
                    pool.shutdownNow();
                    Thread.currentThread().interrupt();
                    throw new CancellationException("Interrupted while describing images");
                }
            }
        }
        return null;
    }

    /**
     * Describes one image, stores the result, and counts it. Problems with this image alone are
     * stored, not thrown; an image that stops the step (model down, lease lost) is not counted.
     */
    private void describeOne(RunContext ctx, ImageElement e, StepProgress.Tracker tracker) throws IOException {
        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        String item = item(e);
        byte[] bytes;
        try (InputStream in = store.open(e.imageKey())) {
            bytes = in.readAllBytes();
        } catch (ObjectNotFoundException nf) {
            images.saveFailure(ctx.runId(), e, "Image file not found: " + e.imageKey());
            tracker.failed(item);
            return;
        }
        try {
            ImageOutcome outcome = describer.describe(bytes, e.contentType(), e.context());
            images.saveOutcome(ctx.runId(), e, outcome);
            switch (outcome) {
                case ImageOutcome.Failed f -> {
                    LOG.warn("Run {}: image {} failed after {} ms: {}", ctx.runId(), e.imageKey(), f.durationMs(), f.error());
                    tracker.failed(item);
                }
                case ImageOutcome.Described d -> tracker.done(item);
                case ImageOutcome.Skipped s -> tracker.done(item);
            }
        } catch (LlmException.Rejected | IllegalArgumentException ex) {
            LOG.warn("Run {}: image {} failed: {}", ctx.runId(), e.imageKey(), ex.getMessage());
            images.saveFailure(ctx.runId(), e, ex.getMessage());
            tracker.failed(item);
        }
    }

    /** "element 1234, page 217": the element index and the 1-based PDF page, as the step log shows them. */
    private static String item(ImageElement e) {
        return "element " + e.elementIndex() + (e.pageIdx() == null ? "" : ", page " + (e.pageIdx() + 1));
    }

    /**
     * Whether the stored row for the element is still good: same image file, not FAILED, and for a
     * description, not outdated by the run's refresh. Skipped images are kept; skipping costs no
     * model call, so there is nothing a refresh would gain.
     */
    static boolean alreadyDone(ImageRepository.@Nullable Saved saved, ImageElement e, Refresh refresh, String model) {
        if (saved == null || !saved.imageKey().equals(e.imageKey())) {
            return false;
        }
        return switch (saved.status()) {
            case FAILED -> false;
            case SKIPPED -> true;
            case DESCRIBED -> !refresh.redo(saved.model(), saved.promptVersion(), saved.describedAt(), model,
                    ImageDescriber.PROMPT_VERSION);
        };
    }

    // ---------------------------------------------------------------- icon twins

    /**
     * Small images whose fingerprint matches an earlier small image, each mapped to that earlier
     * one, in document order. An image that cannot be read or decoded has no twin and is described
     * on its own.
     *
     * @throws ObjectStoreException when the object store fails, which stops the step with Retry
     */
    Map<ImageElement, ImageElement> iconTwins(Collection<ImageElement> files) {
        List<Map.Entry<ImageElement, ImageFingerprint>> originals = new ArrayList<>();
        Map<ImageElement, ImageElement> twins = new LinkedHashMap<>();
        for (ImageElement e : files) {
            if (!small(e)) {
                continue;
            }
            Optional<ImageFingerprint> print;
            try (InputStream in = store.open(e.imageKey())) {
                print = ImageFingerprint.of(in.readAllBytes());
            } catch (ObjectNotFoundException | IOException missing) {
                continue; // reported as missing when the image is described
            }
            if (print.isEmpty()) {
                continue;
            }
            originals.stream()
                    .filter(o -> o.getValue().sameAs(print.get()))
                    .findFirst()
                    .ifPresentOrElse(o -> twins.put(e, o.getKey()), () -> originals.add(Map.entry(e, print.get())));
        }
        return twins;
    }

    /** Whether the image covers at most {@value #ICON_MAX_PAGE_FRACTION} of its page; false when unknown. */
    static boolean small(ImageElement e) {
        List<Double> b = e.bbox();
        if (b == null || b.size() != 4) {
            return false;
        }
        double fraction = Math.max(0, b.get(2) - b.get(0)) * Math.max(0, b.get(3) - b.get(1)) / 1_000_000d;
        return fraction > 0 && fraction <= ICON_MAX_PAGE_FRACTION;
    }

    // ---------------------------------------------------------------- finding the images

    List<ImageElement> elements(RunContext ctx) throws IOException {
        String title = FileNames.stem(ctx.originalFilename());
        if (ContentTypeUtil.isImage(ctx.sourceContentType())) {
            return List.of(new ImageElement(0, ctx.sourceKey(), ctx.sourceContentType(), null, null, null, null, null,
                    new ImageContext(title, null, null, null, null)));
        }

        MineruContentList list;
        try (InputStream in = store.open(MineruContentList.key(ctx.runPrefix(), ctx.documentObjectName()))) {
            list = MineruContentList.read(in, json);
        }
        String mineruPrefix = ObjectKeys.mineruPrefix(ctx.runPrefix());
        List<String> sections = list.sectionPaths();
        int perSide = Math.max(1, props.maxContextChars() / 2);

        List<ImageElement> elements = new ArrayList<>();
        for (int i = 0; i < list.blocks().size(); i++) {
            MineruContentList.Block b = list.blocks().get(i);
            if (!b.isImage()) {
                continue;
            }
            String imgPath = b.imgPath().strip();
            if (imgPath.startsWith("/") || imgPath.contains("..") || imgPath.contains("\\")) {
                LOG.warn("Run {}: ignoring image with unsafe path {}", ctx.runId(), imgPath);
                continue;
            }
            Integer page = b.pageIdx() == null ? null : b.pageIdx() + 1;
            elements.add(new ImageElement(i, mineruPrefix + imgPath, ContentTypeUtil.fromFilename(imgPath),
                    b.pageIdx(), b.bbox(), b.caption(), b.footnote(), sections.get(i),
                    new ImageContext(title, sections.get(i), b.caption(), list.nearbyText(i, perSide), page)));
        }
        return elements;
    }
}
