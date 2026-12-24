package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.core.util.Hashes;
import net.peaxy.gata.intake.chunking.TextRepairInputSource;
import net.peaxy.gata.intake.common.util.ContentTypeUtil;
import net.peaxy.gata.intake.common.util.FileNames;
import net.peaxy.gata.intake.extraction.language.LanguageFilterSource;
import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileResolver;
import net.peaxy.gata.intake.extraction.structure.StructureBuilder;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.TextRepairInputs;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.extraction.table.ReextractionTargets.Target;
import net.peaxy.gata.intake.extraction.table.TableExtractionRepository.Method;
import net.peaxy.gata.intake.extraction.table.TableExtractionRepository.Saved;
import net.peaxy.gata.intake.ingestion.RunRefreshRepository;
import net.peaxy.gata.intake.ingestion.step.ItemCounts;
import net.peaxy.gata.intake.ingestion.step.ModelService;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.StepHandler;
import net.peaxy.gata.intake.ingestion.step.StepProgress;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.worker.RunRepository;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import net.peaxy.gata.intake.llm.failure.ItemFailureProperties;
import net.peaxy.gata.intake.llm.failure.TimeoutStreak;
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

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.imageio.ImageIO;

/**
 * Step 310: read table pages again that MinerU left without rows, rendered as images, or read
 * unreliably, and store each page's grid in gata_table_extractions for step 320.
 *
 * <p>It builds the same structure and classification as step 320 (both are pure and take a second
 * or two), normalizes the MinerU tables to find the unreliable ones, and reads the pages
 * {@link ReextractionTargets} selects. It is the first step to build the structure, so it records
 * the run's extraction profile; steps 320 and 400 then build the same one, with the same text-repair
 * inputs ({@link TextRepairInputSource}), so captions and section paths given to the vision model are
 * the repaired text. Tables in another language than the run's are left out of it
 * ({@link LanguageFilterSource}), so they are not read.
 *
 * <p><b>Reading.</b> Each page's table image (MinerU's crop of the table block, or the image block
 * read as a table) goes to {@link TableImageReader} as MinerU stored it. A table printed sideways
 * is turned first and sent as PNG:
 * {@link OrientationProbe} tells upright from sideways but not which way, so a sideways image is
 * turned 90° clockwise, and read turned 270° when that fails.
 *
 * <p><b>Jobs.</b> The pages of one table are read in order on one virtual thread, tables in
 * parallel. A table read whole (an image table, an unreliable table) has no trusted column names,
 * so its first page is read with its own header and the column names found there go with the
 * pages after it. The vision server's limit is {@link net.peaxy.gata.intake.llm.VisionCallLimiter}.
 *
 * <p><b>Re-running.</b> A stored page is kept while its image key is the same and it was READ, unless
 * the run's refresh marks it outdated (another model or prompt version, or read before the
 * refresh). FAILED pages are read again. Pages no longer selected are deleted.
 *
 * <p><b>Errors.</b> A missing or unreadable content list fails the step. A vision server that is
 * down, or an object store error, stops it with Retry; what finished is kept, and the error names
 * the page it stopped on. A page that cannot be read (image missing, unusable model answer, a call
 * that timed out) is stored as FAILED and the step continues; its table stays without rows on that
 * page in step 320. Several pages in a row timing out stop the step instead ({@link TimeoutStreak}).
 *
 * <p><b>Failed calls</b> are kept in gata_llm_failures under the page's element
 * ({@link TableExtractionRepository}). An upright page is recorded with its object key, so the
 * failure API can send the request again; a page sent turned is a PNG made here, which no stored
 * object holds, so its image is recorded without a key.
 */
@Component
public class TableReextractionStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(TableReextractionStepHandler.class);

    static final Step STEP = Step.REREAD_TABLE_PAGES;

    private final ContentLists contentLists;
    private final ExtractionProfileResolver resolver;
    private final RunRepository runs;
    private final TableClassificationRepository classification;
    private final TableExtractionRepository extractions;
    private final TableImageReader reader;
    private final ObjectStoreService store;
    private final StepProgress progress;
    private final RunRefreshRepository refreshes;
    private final ItemFailureProperties itemFailures;
    private final LanguageFilterSource languageFilters;
    private final TextRepairInputSource textRepairInputs;

    public TableReextractionStepHandler(ContentLists contentLists, ExtractionProfileResolver resolver,
                                        RunRepository runs, TableClassificationRepository classification,
                                        TableExtractionRepository extractions, TableImageReader reader,
                                        ObjectStoreService store, StepProgress progress,
                                        RunRefreshRepository refreshes, ItemFailureProperties itemFailures,
                                        LanguageFilterSource languageFilters, TextRepairInputSource textRepairInputs) {
        this.contentLists = contentLists;
        this.resolver = resolver;
        this.runs = runs;
        this.classification = classification;
        this.extractions = extractions;
        this.reader = reader;
        this.store = store;
        this.progress = progress;
        this.refreshes = refreshes;
        this.itemFailures = itemFailures;
        this.languageFilters = languageFilters;
        this.textRepairInputs = textRepairInputs;
    }

    @Override
    public Step step() {
        return STEP;
    }

    /** What every page read of the attempt shares. */
    private record Job(RunContext ctx, String mineruPrefix, String title, Map<Integer, Saved> saved, Refresh refresh,
                       String model, StepProgress.Tracker tracker, TimeoutStreak timeouts) {
    }

    @Override
    public StepResult execute(RunContext ctx) {
        long start = System.nanoTime();
        ContentList list;
        try {
            Optional<ContentList> loaded = contentLists.load(ctx.runPrefix());
            if (loaded.isEmpty()) {
                return StepResult.fail("Content list not found under " + ctx.runPrefix());
            }
            list = loaded.get();
        } catch (ContentListException e) {
            return StepResult.fail("Content list is not readable: " + e.getMessage());
        } catch (ObjectStoreException | UncheckedIOException e) {
            return StepResult.retry("Reading the content list failed: " + e.getMessage());
        }

        ExtractionProfileResolver.Resolved resolved = resolver.forRun(ctx.runId(), list);
        if (resolved.source() != ExtractionProfileResolver.Source.RUN
                && !runs.setExtractionProfile(ctx.runId(), ctx.workerId(), resolved.profile().id())) {
            throw new CancellationException("Lease lost");
        }
        TextRepairInputs inputs = textRepairInputs.forDocument(ctx.documentId());
        StructuredDocument doc = StructureBuilder.build(list, resolved.conventions(), inputs,
                languageFilters.forRun(ctx.runId()));
        TableClassification classified = TableClassifier.classify(list, doc, classification.imageHints(ctx.runId()),
                classification.imagesDescribed(ctx.runId()));
        Map<Integer, Unit.Table> units = TableExtractionStepHandler.tablesByElement(doc);
        Map<Integer, NormalizedTable> grids = new HashMap<>();
        units.forEach((element, unit) ->
                grids.put(element, TableNormalizer.normalize(unit, -1, resolved.conventions().columnNames())));

        Map<Integer, List<Target>> targets = ReextractionTargets.select(classified.tables(), grids);
        List<Integer> elements = targets.values().stream().flatMap(List::stream)
                .map(t -> t.part().elementIndex()).toList();
        Map<Integer, Saved> saved = extractions.existing(ctx.runId());
        extractions.deleteOthers(ctx.runId(), elements);

        Refresh refresh = refreshes.forRun(ctx.runId());
        String model = reader.model();
        String mineruPrefix = ObjectKeys.mineruPrefix(ctx.runPrefix());
        long todo = targets.values().stream().flatMap(List::stream)
                .filter(t -> !reusable(saved.get(t.part().elementIndex()), imageKey(mineruPrefix, t), refresh, model))
                .count();
        LOG.info("Run {}: {} tables, {} pages to re-extract, {} to read (refresh {})", ctx.runId(), targets.size(),
                elements.size(), todo, refresh.mode());

        Job job = new Job(ctx, mineruPrefix, FileNames.stem(ctx.originalFilename()), saved, refresh, model,
                progress.start(ctx.runId(), STEP, (int) todo),
                new TimeoutStreak(itemFailures.maxConsecutiveTimeouts()));
        StepResult stopped = readAll(job, targets.values());
        if (stopped != null) {
            return stopped;
        }
        Map<String, Object> summary = extractions.summary(ctx.runId());
        Map<String, Object> details = new LinkedHashMap<>(summary);
        details.put("readThisAttempt", todo);
        details.put("timedOut", job.timeouts().count());
        details.put("durationMs", (System.nanoTime() - start) / 1_000_000);
        return StepResult.done(details, ItemCounts.of(ItemCounts.count(summary, "pages"),
                ItemCounts.count(summary, "read"), ItemCounts.count(summary, "failed"), 0)
                .withFirstError(extractions.firstError(ctx.runId())));
    }

    // ---------------------------------------------------------------- jobs

    /**
     * Reads every table's pages, tables concurrently, and waits for all of them.
     *
     * @return null when every page has a stored result; otherwise the Retry that stops the step
     */
    private @Nullable StepResult readAll(Job job, Iterable<List<Target>> tables) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (List<Target> table : tables) {
                futures.add(pool.submit(() -> {
                    readTable(job, table);
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (ExecutionException ee) {
                    // Stop the remaining tables; they would hit the same problem. Closing the pool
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
                    throw new CancellationException("Interrupted while re-extracting tables");
                }
            }
        }
        return null;
    }

    /**
     * Reads one table's pages in order. Pages with column names from MinerU use them; the others
     * use the column names found on the first page read without them.
     */
    private void readTable(Job job, List<Target> pages) {
        List<String> found = List.of();
        for (Target t : pages) {
            if (!job.ctx().leaseHeld().getAsBoolean()) {
                throw new CancellationException("Lease lost");
            }
            String key = imageKey(job.mineruPrefix(), t);
            Saved s = job.saved().get(t.part().elementIndex());
            List<List<String>> rows = reusable(s, key, job.refresh(), job.model())
                    ? s.rows()
                    : readPage(job, t, key, t.columns().isEmpty() ? found : t.columns());
            if (t.columns().isEmpty() && found.isEmpty() && rows != null) {
                found = headerColumns(rows);
            }
        }
    }

    /**
     * Reads one page, stores the result, and counts it.
     *
     * @return the grid, or null when the page could not be read
     */
    private @Nullable List<List<String>> readPage(Job job, Target t, String key, List<String> columns) {
        RunContext ctx = job.ctx();
        String item = item(t);
        byte[] bytes;
        try (InputStream in = store.open(key)) {
            bytes = in.readAllBytes();
        } catch (ObjectNotFoundException nf) {
            return failed(job, t, key, 0, "Image file not found: " + key);
        } catch (IOException e) {
            return failed(job, t, key, 0, "Image not readable: " + e.getMessage());
        }
        BufferedImage image;
        try {
            image = ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (IOException e) {
            image = null;
        }
        if (image == null) {
            return failed(job, t, key, 0, "Image format not readable: " + key);
        }

        TableImageReader.Context context = new TableImageReader.Context(job.title(), t.sectionPath(), t.caption(),
                t.part().pageLabel(), columns);
        boolean sideways = OrientationProbe.measure(image).orientation() == PartProbe.Orientation.VERTICAL;
        int rotation = sideways ? 90 : 0;
        // Only the stored file can be sent again by the failure API; a turned page is a new PNG.
        Map<String, String> imageKeys = Map.of(Hashes.sha256Hex(bytes), key);
        long start = System.nanoTime();
        try {
            TableImageReader.Outcome outcome;
            try {
                // An upright image goes as MinerU stored it; a turned one is encoded again.
                outcome = sideways
                        ? reader.read(png(rotated(image, rotation)), "image/png", context)
                        : reader.read(bytes, ContentTypeUtil.fromFilename(key), context);
                job.timeouts().answered();
                if (sideways && outcome instanceof TableImageReader.Outcome.Failed first) {
                    LOG.info("Run {}: {} not read turned 90° ({}); trying 270°", ctx.runId(), item, first.error());
                    rotation = 270;
                    TableImageReader.Outcome turned = reader.read(png(rotated(image, rotation)), "image/png", context);
                    outcome = turned instanceof TableImageReader.Outcome.Failed second
                            ? new TableImageReader.Outcome.Failed(second.error(), second.model(),
                            first.durationMs() + second.durationMs(), second.outputTokens(),
                            concat(first.calls(), second.calls()))
                            : turned;
                }
            } catch (LlmException.TimedOut timedOut) {
                List<FailedCall> calls = job.timeouts().timedOut(timedOut, item);
                // The duration includes any wait for a call permit; the message has the call's own time.
                outcome = new TableImageReader.Outcome.Failed("Timed out: " + timedOut.getMessage(), reader.model(),
                        (System.nanoTime() - start) / 1_000_000, null, calls);
            } catch (LlmException.Unavailable u) {
                throw new LlmException.Unavailable(item + ": " + u.getMessage(), u);
            }
            return switch (outcome) {
                case TableImageReader.Outcome.Read r -> {
                    extractions.saveRead(ctx.runId(), t, Method.VISION, key, rotation, r);
                    job.tracker().done(item);
                    yield r.rows();
                }
                case TableImageReader.Outcome.Failed f -> {
                    LOG.warn("Run {}: {} failed after {} ms ({} calls recorded): {}", ctx.runId(), item, f.durationMs(),
                            f.calls().size(), f.error());
                    extractions.saveFailure(ctx.runId(), t, Method.VISION, key, rotation, f.error(), f.model(),
                            f.durationMs(), f.outputTokens(), f.calls(), imageKeys);
                    job.tracker().failed(item);
                    yield null;
                }
            };
        } catch (IllegalArgumentException e) {
            return failed(job, t, key, rotation, e.getMessage());
        }
    }

    /** A page that failed before any model call (image missing or not readable, refused). */
    private @Nullable List<List<String>> failed(Job job, Target t, String key, int rotation, String error) {
        extractions.saveFailure(job.ctx().runId(), t, Method.VISION, key, rotation, error, null, null, null,
                List.of(), Map.of());
        job.tracker().failed(item(t));
        return null;
    }

    private static <T> List<T> concat(List<T> a, List<T> b) {
        List<T> all = new ArrayList<>(a.size() + b.size());
        all.addAll(a);
        all.addAll(b);
        return all;
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Whether the stored page is still good: same image, READ, and not outdated by the run's refresh.
     */
    static boolean reusable(@Nullable Saved saved, String imageKey, Refresh refresh, String model) {
        return saved != null && saved.imageKey().equals(imageKey)
                && saved.status() == TableExtractionRepository.Status.READ
                && !refresh.redo(saved.model(), saved.promptVersion(), saved.extractedAt(), model,
                TableImageReader.PROMPT_VERSION);
    }

    /**
     * Column names from the header of a page's grid, found the way {@link TableNormalizer} finds
     * them; empty when the grid has no row below a header.
     */
    static List<String> headerColumns(List<List<String>> rows) {
        if (rows.size() < 2) {
            return List.of();
        }
        TableNormalizer.Header header = TableNormalizer.header(rows);
        List<List<String>> naming = header.naming(rows.subList(0, header.rows()));
        return naming.isEmpty() ? List.of() : TableNormalizer.columns(naming, rows.getFirst().size());
    }

    /**
     * MinerU's image path under the run's mineru prefix. {@link ReextractionTargets} leaves out paths
     * that could leave the prefix, so none reaches here.
     */
    static String imageKey(String mineruPrefix, Target t) {
        return mineruPrefix + t.part().imagePath().strip();
    }

    /** "Table 7-8, page 7-215" for the progress view. */
    static String item(Target t) {
        String name = t.caption() == null || t.caption().isBlank() ? "Uncaptioned table" : abbreviate(t.caption());
        return name + ", page " + t.part().pageLabel();
    }

    private static String abbreviate(String caption) {
        return caption.length() <= 60 ? caption : caption.substring(0, 57) + "...";
    }

    /** The image turned clockwise by {@code degrees} (0, 90, or 270). */
    static BufferedImage rotated(BufferedImage image, int degrees) {
        if (degrees == 0) {
            return image;
        }
        int w = image.getWidth();
        int h = image.getHeight();
        BufferedImage out = new BufferedImage(h, w, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setColor(Color.WHITE); // a transparent PNG would otherwise turn black
            g.fillRect(0, 0, h, w);
            g.translate(degrees == 90 ? h : 0, degrees == 90 ? 0 : w);
            g.rotate(Math.toRadians(degrees));
            g.drawImage(image, 0, 0, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    /** PNG keeps thin glyph strokes that a second JPEG compression would blur. */
    static byte[] png(BufferedImage image) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("PNG encoding failed", e);
        }
    }
}
