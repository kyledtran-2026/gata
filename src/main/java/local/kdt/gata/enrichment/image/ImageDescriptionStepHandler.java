package local.kdt.gata.enrichment.image;

import local.kdt.gata.common.util.ContentTypeUtil;
import local.kdt.gata.common.util.FileNames;
import local.kdt.gata.ingestion.step.RunContext;
import local.kdt.gata.ingestion.step.StepHandler;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * <p><b>Re-running.</b> Each result is saved as soon as its image is done. A later attempt keeps
 * rows that are DESCRIBED or SKIPPED for the same image file, and processes only FAILED and missing
 * ones. That differs from steps that delete their rows first: here every row is a model call worth
 * keeping, and the input (the run's MinerU output) does not change between attempts.
 *
 * <p><b>Errors.</b> A model server that is down, or an object store error, stops the step with
 * Retry; whatever finished is kept. A problem with one image (unusable model answer, image too
 * large, file missing) is stored as a FAILED row and the step continues, so one bad image does not
 * stop the document. FAILED images are tried again whenever the step runs again (a retrigger or a
 * new run).
 */
@Component
public class ImageDescriptionStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ImageDescriptionStepHandler.class);

    static final int STEP_ID = 25;

    private final ObjectStoreService store;
    private final ImageDescriber describer;
    private final ImageRepository images;
    private final ImageDescriptionProperties props;
    private final JsonMapper json;

    public ImageDescriptionStepHandler(ObjectStoreService store, ImageDescriber describer, ImageRepository images,
                                       ImageDescriptionProperties props, JsonMapper json) {
        this.store = store;
        this.describer = describer;
        this.images = images;
        this.props = props;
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
        List<ImageElement> todo = firstByKey.values().stream()
                .filter(e -> !alreadyDone(saved.get(e.elementIndex()), e))
                .toList();
        LOG.info("Run {}: {} image elements, {} files, {} to describe", ctx.runId(), elements.size(),
                firstByKey.size(), todo.size());

        StepResult stopped = describeAll(ctx, todo);
        if (stopped != null) {
            return stopped;
        }
        for (ImageElement repeat : repeats) {
            images.copy(ctx.runId(), firstByKey.get(repeat.imageKey()).elementIndex(), repeat);
        }

        Map<String, Object> details = new LinkedHashMap<>(images.summary(ctx.runId()));
        details.put("elements", elements.size());
        details.put("files", firstByKey.size());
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
    private @Nullable StepResult describeAll(RunContext ctx, List<ImageElement> todo) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(todo.size());
            for (ImageElement e : todo) {
                futures.add(pool.submit(() -> {
                    describeOne(ctx, e);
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

    /** Describes one image and stores the result. Problems with this image alone are stored, not thrown. */
    private void describeOne(RunContext ctx, ImageElement e) throws IOException {
        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        byte[] bytes;
        try (InputStream in = store.open(e.imageKey())) {
            bytes = in.readAllBytes();
        } catch (ObjectNotFoundException nf) {
            images.saveFailure(ctx.runId(), e, "Image file not found: " + e.imageKey());
            return;
        }
        try {
            images.saveOutcome(ctx.runId(), e, describer.describe(bytes, e.contentType(), e.context()));
        } catch (LlmException.Rejected | IllegalArgumentException ex) {
            LOG.warn("Run {}: image {} failed: {}", ctx.runId(), e.imageKey(), ex.getMessage());
            images.saveFailure(ctx.runId(), e, ex.getMessage());
        }
    }

    private static boolean alreadyDone(ImageRepository.@Nullable Saved saved, ImageElement e) {
        return saved != null
                && saved.imageKey().equals(e.imageKey())
                && saved.status() != ImageRepository.Status.FAILED;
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