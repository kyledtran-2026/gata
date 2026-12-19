package net.peaxy.gata.intake.enrichment.image;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.common.util.ContentTypeUtil;
import net.peaxy.gata.intake.common.util.FileNames;
import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.ingestion.RunRefreshRepository;
import net.peaxy.gata.intake.ingestion.step.ItemCounts;
import net.peaxy.gata.intake.ingestion.step.ModelService;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.StepHandler;
import net.peaxy.gata.intake.ingestion.step.StepProgress;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.ingestion.step.Steps;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import net.peaxy.gata.intake.llm.failure.ItemFailureProperties;
import net.peaxy.gata.intake.llm.failure.ItemLabels;
import net.peaxy.gata.intake.llm.failure.TimeoutStreak;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ContentListException;
import net.peaxy.gata.intake.objectstore.ObjectKeys;
import net.peaxy.gata.intake.objectstore.ObjectNotFoundException;
import net.peaxy.gata.intake.objectstore.ObjectStoreException;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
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
 * Step 300: describe every image of the run with the vision model and store the results in
 * gata_images.
 *
 * <p>Images come from the run's content list ({@link ContentLists}, the same one steps 310 to 400
 * read), which gives each image its caption, page, bounding box and the text around it, and its
 * element index. When the upload itself is an image (png, jpg), there is no MinerU output and the
 * source file is described as element 0.
 *
 * <p><b>Concurrency.</b> All images of the run are started at once, each on its own virtual thread.
 * The real limit is in {@link ImageDescriber}: one fair semaphore per instance
 * (gata.enrichment.image.max-concurrent-calls) shared by every run, so the vision server sees a
 * steady number of requests and images wait in arrival order. How many runs do this step at the
 * same time is set by gata.worker.concurrency."300", as for every step.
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
 * copies that one's result. Large images, and images without a box (Word, PowerPoint, and HTML
 * files have no page layout), are always described, because two sheets of a drawing can look
 * alike at a fingerprint's resolution.
 *
 * <p><b>Re-running.</b> Each result is saved as soon as its image is done. A later attempt keeps
 * rows that are DESCRIBED or SKIPPED for the same image file, and processes only FAILED and missing
 * ones. After a refresh of the run ({@link Refresh}) it also redoes DESCRIBED rows the refresh
 * marks as outdated: written by another model or prompt version (STALE), or before the refresh
 * was requested (ALL). That differs from steps that delete their rows first: here every row is a model call worth
 * keeping, and the input (the run's MinerU output) does not change between attempts.
 *
 * <p><b>Errors.</b> A model server that is down, or an object store error, stops the step with
 * Retry; whatever finished is kept, and the error names the image it stopped on. A problem with one
 * image (unusable model answer, a call that timed out, image too large, file missing) is stored as a
 * FAILED row and the step continues, so one bad image does not stop the document; the failed calls
 * are kept in gata_llm_failures ({@link ImageRepository}). Several images in a row timing out stop
 * the step instead ({@link TimeoutStreak}). FAILED images are tried again whenever the step runs
 * again (a retrigger or a new run), and a refresh in FAILED mode redoes only them.
 */
@Component
public class ImageDescriptionStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ImageDescriptionStepHandler.class);

    static final int STEP_ID = Steps.DESCRIBE_IMAGES;
    /** Images up to this share of the page (MinerU's 0..1000 scale) are compared by fingerprint. */
    static final double ICON_MAX_PAGE_FRACTION = 0.025;

    private final ObjectStoreService store;
    private final ContentLists contentLists;
    private final ImageDescriber describer;
    private final ImageRepository images;
    private final ImageDescriptionProperties props;
    private final StepProgress progress;
    private final RunRefreshRepository refreshes;
    private final ItemFailureProperties itemFailures;

    public ImageDescriptionStepHandler(ObjectStoreService store, ContentLists contentLists, ImageDescriber describer,
                                       ImageRepository images, ImageDescriptionProperties props, StepProgress progress,
                                       RunRefreshRepository refreshes, ItemFailureProperties itemFailures) {
        this.store = store;
        this.contentLists = contentLists;
        this.describer = describer;
        this.images = images;
        this.props = props;
        this.progress = progress;
        this.refreshes = refreshes;
        this.itemFailures = itemFailures;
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
            Optional<List<ImageElement>> found = elements(ctx);
            if (found.isEmpty()) {
                // Step 200 finished, so its output must exist. Retrying will not make it appear.
                return StepResult.fail("Content list not found under " + ctx.runPrefix());
            }
            elements = found.get();
        } catch (ContentListException e) {
            return StepResult.fail("Content list is not readable: " + e.getMessage());
        } catch (ObjectStoreException | UncheckedIOException e) {
            return StepResult.retry("Reading the content list failed: " + e.getMessage());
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
        TimeoutStreak timeouts = new TimeoutStreak(itemFailures.maxConsecutiveTimeouts());
        StepResult stopped = describeAll(ctx, todo, timeouts, tracker);
        if (stopped != null) {
            return stopped;
        }
        // Twins first: a repeat of a twin's file copies the twin's row.
        twins.forEach((twin, original) -> images.copy(ctx.runId(), original.elementIndex(), twin));
        for (ImageElement repeat : repeats) {
            images.copy(ctx.runId(), firstByKey.get(repeat.imageKey()).elementIndex(), repeat);
        }

        Map<String, Object> summary = images.summary(ctx.runId());
        Map<String, Object> details = new LinkedHashMap<>(summary);
        details.put("elements", elements.size());
        details.put("files", firstByKey.size());
        details.put("iconTwins", twins.size());
        details.put("describedThisAttempt", todo.size());
        details.put("timedOut", timeouts.count());
        details.put("durationMs", (System.nanoTime() - start) / 1_000_000);
        return StepResult.done(details, counts(summary, images.firstError(ctx.runId())));
    }

    /**
     * The run's images as items: every element counts, repeats and icon twins included, because
     * each is a figure a reader may look for. Skipped images are too small to describe on purpose.
     */
    static ItemCounts counts(Map<String, Object> summary, @Nullable String firstError) {
        long described = ItemCounts.count(summary, "described");
        long skipped = ItemCounts.count(summary, "skipped");
        long failed = ItemCounts.count(summary, "failed");
        return new ItemCounts(described + skipped + failed, described, failed, skipped, firstError);
    }

    // ---------------------------------------------------------------- describing

    /**
     * Describes the images concurrently and waits for all of them.
     *
     * @return null when every image has a stored result; otherwise the Retry that stops the step
     */
    private @Nullable StepResult describeAll(RunContext ctx, List<ImageElement> todo, TimeoutStreak timeouts,
                                             StepProgress.Tracker tracker) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(todo.size());
            for (ImageElement e : todo) {
                futures.add(pool.submit(() -> {
                    describeOne(ctx, e, timeouts, tracker);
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
                        // A streak of timeouts (TimeoutStreak): the server answers, so retry it.
                        case LlmException.TimedOut t -> StepResult.retry("Vision model timing out: " + t.getMessage());
                        case LlmException.Unavailable u ->
                                StepResult.paused(ModelService.VISION, "Vision model unavailable: " + u.getMessage());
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
     * stored, not thrown: an unusable answer, or a call that timed out (a streak of those stops the
     * step, see {@link TimeoutStreak}). An image that stops the step (model down, lease lost) is not
     * counted, and the model's error is given the image's name, so the step's error says where it
     * stopped.
     */
    private void describeOne(RunContext ctx, ImageElement e, TimeoutStreak timeouts, StepProgress.Tracker tracker)
            throws IOException {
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
        long start = System.nanoTime();
        try {
            ImageOutcome outcome;
            try {
                outcome = describer.describe(bytes, e.contentType(), e.context());
                if (!(outcome instanceof ImageOutcome.Skipped)) {
                    timeouts.answered(); // a skip made no call, so it says nothing about the server
                }
            } catch (LlmException.TimedOut timedOut) {
                List<FailedCall> calls = timeouts.timedOut(timedOut, item);
                // The duration includes any wait for a call permit; the message has the call's own time.
                outcome = new ImageOutcome.Failed("Timed out: " + timedOut.getMessage(), null, describer.model(),
                        (System.nanoTime() - start) / 1_000_000, null, calls);
            } catch (LlmException.Unavailable u) {
                throw new LlmException.Unavailable(item + ": " + u.getMessage(), u);
            }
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

    /** "image element 1234, page 217 "Figure 3-2 …"": as the step log, errors and failure records name it. */
    private static String item(ImageElement e) {
        return ItemLabels.image(e.elementIndex(), e.pageIdx(), e.caption());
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

    /**
     * The run's images; empty when the run has no content list. An uploaded image is its own
     * element 0. Otherwise every image block with a path inside the run's MinerU output is one
     * element, keyed by its element index in the content list.
     */
    Optional<List<ImageElement>> elements(RunContext ctx) {
        String title = FileNames.stem(ctx.originalFilename());
        if (ContentTypeUtil.isImage(ctx.sourceContentType())) {
            return Optional.of(List.of(new ImageElement(0, ctx.sourceKey(), ctx.sourceContentType(), null, null, null,
                    null, null, new ImageContext(title, null, null, null, null))));
        }
        Optional<ContentList> loaded = contentLists.load(ctx.runPrefix());
        if (loaded.isEmpty()) {
            return Optional.empty();
        }
        List<Block> blocks = loaded.get().blocks().toList();
        String mineruPrefix = ObjectKeys.mineruPrefix(ctx.runPrefix());
        List<@Nullable String> sections = ImageContexts.sectionPaths(blocks);
        int perSide = Math.max(1, props.maxContextChars() / 2);

        List<ImageElement> elements = new ArrayList<>();
        for (int i = 0; i < blocks.size(); i++) {
            if (!(blocks.get(i) instanceof Block.Image image) || image.imagePath() == null) {
                continue;
            }
            String imgPath = image.imagePath().strip();
            if (imgPath.isEmpty() || imgPath.startsWith("/") || imgPath.contains("..") || imgPath.contains("\\")
                    || imgPath.contains("://") || imgPath.startsWith("data:")) {
                LOG.warn("Run {}: ignoring image with unsafe path {}", ctx.runId(), imgPath);
                continue;
            }
            int pageIdx = image.ref().pageIdx();
            String caption = ImageContexts.text(image.caption());
            elements.add(new ImageElement(image.ref().elementIndex(), mineruPrefix + imgPath,
                    ContentTypeUtil.fromFilename(imgPath), pageIdx, ImageContexts.bbox(image.ref().bbox()), caption,
                    ImageContexts.text(image.footnote()), sections.get(i),
                    new ImageContext(title, sections.get(i), caption, ImageContexts.nearbyText(blocks, i, perSide),
                            pageIdx + 1)));
        }
        return Optional.of(elements);
    }
}
