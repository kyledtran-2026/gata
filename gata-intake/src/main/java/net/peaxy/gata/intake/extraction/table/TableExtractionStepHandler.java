package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.chunking.TextRepairInputSource;
import net.peaxy.gata.intake.common.util.FileNames;
import net.peaxy.gata.intake.extraction.language.LanguageFilterSource;
import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileResolver;
import net.peaxy.gata.intake.extraction.structure.Caption;
import net.peaxy.gata.intake.extraction.structure.StructureBuilder;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.TextRepairInputs;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.extraction.table.TableRepository.DescriptionPlan;
import net.peaxy.gata.intake.extraction.table.TableRepository.NewTable;
import net.peaxy.gata.intake.extraction.table.TableRepository.Saved;
import net.peaxy.gata.intake.extraction.table.TableRepository.SkipReason;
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
import net.peaxy.gata.intake.llm.failure.ItemRef;
import net.peaxy.gata.intake.llm.failure.TimeoutStreak;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ContentListException;
import net.peaxy.gata.intake.objectstore.ObjectStoreException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Step 320: classify every table of the run, put in the pages step 310 read again, normalize its
 * rows, describe the data tables with the chat model, and store the result in gata_tables and
 * gata_table_rows.
 *
 * <p>It runs after step 300, whose image results let the classifier find tables MinerU read as
 * images, and step 310, which reads the pages MinerU left without rows or read unreliably; and
 * before chunking (400), which serializes the stored rows with {@link TableRowSerializer}. The
 * structure is built with the run's extraction profile ({@link ExtractionProfileResolver#forRun}),
 * which step 310 recorded on the run, and with the document's text-repair inputs
 * ({@link TextRepairInputSource}: project words, split-word and spacing decisions), so steps 310,
 * 320, and 400 build the same structure: captions and section paths given to the description model
 * are the repaired text, as in the chunks.
 * Tables in another language than the run's are left out of it ({@link LanguageFilterSource}), so
 * they are neither stored nor described.
 *
 * <p><b>Header.</b> MinerU's tables have their header rows found by {@link TableNormalizer}. A table
 * of an authored file (step 210: Markdown, CSV, spreadsheet) has exactly one header row, its first.
 *
 * <p><b>Columns.</b> Tables are normalized with the profile's column names
 * ({@link net.peaxy.gata.intake.extraction.structure.DocumentConventions#columnNames()}), so the parts
 * lists of a manual share one set of names however MinerU spelled them.
 *
 * <p><b>Re-read pages.</b> {@link ExtractedParts} fills each page without MinerU rows with its
 * re-read grid, builds an image table from its image's grid, and replaces an unreliable table by its
 * re-read pages when those make a reliable table. The category stays as classified; what changes is
 * whether every page has rows.
 *
 * <p><b>What is described.</b> A real or image table with rows on every page and a readable header.
 * Drawing tables belong to their figure and layout boxes are text; a data table with a page still
 * without rows waits for step 310 (INCOMPLETE), and one whose header stays fused into one cell is
 * not described (HEADER_COLLAPSED). All are stored with their category and a skip reason.
 *
 * <p><b>Progress.</b> The number of tables to describe in this attempt is recorded once the tables
 * are stored, and each finished description counts one, through {@link StepProgress}; the
 * gata_step_progress view shows the counts and a rough time remaining.
 *
 * <p><b>Re-running.</b> Tables and rows are rewritten on every attempt; descriptions are kept when
 * the table's content hash is unchanged, so a retry or retrigger only pays for new, changed, and
 * FAILED tables. The hash covers the caption and section path, so a table whose caption the repair
 * changed ("Standard G rade 8 U N F" read as "Standard Grade 8 UNF") is described again. A table
 * whose pages step 310 read again has new rows, so it is described again.
 * After a refresh of the run ({@link Refresh}) descriptions it marks as outdated are written again
 * too: by another model or prompt version (STALE), or before the refresh was requested (ALL).
 * Tables no longer found are deleted.
 *
 * <p><b>Errors.</b> A content list that is missing or unreadable fails the step: step 200 or 210
 * finished, so retrying will not change it. An object store error or a chat server that is down
 * stops the step with Retry; whatever finished is kept, and the error names the table it was on. A
 * problem with one table (unusable model answer, or a call that timed out) is stored as FAILED, with
 * the time and tokens the calls took, and the step continues; its failed calls are stored in
 * gata_llm_failures under the table's element ({@link ItemRef#table}), so they can be read through
 * the failure API and sent again. {@code gata.llm.items.max-consecutive-timeouts} tables in a row
 * timing out stop the step instead ({@link TimeoutStreak}).
 */
@Component
public class TableExtractionStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(TableExtractionStepHandler.class);

    static final Step STEP = Step.EXTRACT_TABLES;

    private final ContentLists contentLists;
    private final ExtractionProfileResolver resolver;
    private final RunRepository runs;
    private final TableClassificationRepository classification;
    private final TableRepository tables;
    private final TableExtractionRepository extractions;
    private final TableDescriber describer;
    private final StepProgress progress;
    private final RunRefreshRepository refreshes;
    private final ItemFailureProperties itemFailures;
    private final JsonMapper json;
    private final LanguageFilterSource languageFilters;
    private final TextRepairInputSource textRepairInputs;

    public TableExtractionStepHandler(ContentLists contentLists, ExtractionProfileResolver resolver,
                                      RunRepository runs, TableClassificationRepository classification,
                                      TableRepository tables, TableExtractionRepository extractions,
                                      TableDescriber describer, StepProgress progress,
                                      RunRefreshRepository refreshes, ItemFailureProperties itemFailures,
                                      JsonMapper json, LanguageFilterSource languageFilters,
                                      TextRepairInputSource textRepairInputs) {
        this.contentLists = contentLists;
        this.resolver = resolver;
        this.runs = runs;
        this.classification = classification;
        this.tables = tables;
        this.extractions = extractions;
        this.describer = describer;
        this.progress = progress;
        this.refreshes = refreshes;
        this.itemFailures = itemFailures;
        this.json = json;
        this.languageFilters = languageFilters;
        this.textRepairInputs = textRepairInputs;
    }

    @Override
    public Step step() {
        return STEP;
    }

    /**
     * A table waiting for its description.
     *
     * @param item the table as failure records name it: its first element and first page
     */
    private record ToDescribe(UUID tableId, ItemRef item, TableDescriber.Input input) {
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

        // Step 310 records the profile; a run whose step list leaves 310 out records it here.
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
        Map<Integer, Unit.Table> units = tablesByElement(doc);
        Map<Integer, List<List<String>>> reread = extractions.grids(ctx.runId());

        Map<Integer, Saved> saved = tables.existing(ctx.runId());
        tables.deleteOthers(ctx.runId(), classified.tables().stream().map(TableCandidate::elementIndex).toList());

        Refresh refresh = refreshes.forRun(ctx.runId());
        String model = describer.model();
        String title = FileNames.stem(ctx.originalFilename());
        // An authored table's header is its first row (GFM by syntax, sheets checked by step 210);
        // MinerU's is found by the normalizer.
        int headerRows = list.authored() ? 1 : ExtractedParts.FIND_HEADER;
        List<ToDescribe> todo = new ArrayList<>();
        int rereadTables = 0;
        for (TableCandidate c : classified.tables()) {
            ExtractedParts.Result built = ExtractedParts.build(c, units.get(c.elementIndex()), reread,
                    resolved.conventions().columnNames(), headerRows);
            if (!built.reextractedPages().isEmpty()) {
                rereadTables++;
            }
            NormalizedTable grid = built.grid();
            NewTable t = newTable(c, grid);
            DescriptionPlan plan = plan(c, grid, built.complete(), saved.get(c.elementIndex()), t.contentSha256(),
                    refresh, model);
            UUID id = tables.save(ctx.runId(), t, plan);
            if (plan instanceof DescriptionPlan.Pending) {
                TableDescriber.Input input = new TableDescriber.Input(title, c.sectionPath(), c.caption(), c.pages(), grid);
                todo.add(new ToDescribe(id, ItemRef.table(t.elementIndex(), t.firstPageIdx(), item(input)), input));
            }
        }
        LOG.info("Run {}: {} tables, {} with re-read pages, {} to describe (profile {} v{}, refresh {})", ctx.runId(),
                classified.tables().size(), rereadTables, todo.size(), resolved.profile().name(),
                resolved.profile().version(), refresh.mode());

        StepProgress.Tracker tracker = progress.start(ctx.runId(), STEP, todo.size());
        TimeoutStreak timeouts = new TimeoutStreak(itemFailures.maxConsecutiveTimeouts());
        StepResult stopped = describeAll(ctx, todo, timeouts, tracker);
        if (stopped != null) {
            return stopped;
        }
        Map<String, Object> summary = tables.summary(ctx.runId());
        Map<String, Object> details = new LinkedHashMap<>(summary);
        details.put("profile", resolved.profile().name() + " v" + resolved.profile().version());
        details.put("tablesWithRereadPages", rereadTables);
        details.put("describedThisAttempt", todo.size());
        details.put("timedOut", timeouts.count());
        details.put("durationMs", (System.nanoTime() - start) / 1_000_000);
        return StepResult.done(details, counts(summary, tables.firstError(ctx.runId())));
    }

    /**
     * The run's tables as items: described, skipped on purpose (incomplete grids and the like), or
     * failed. A finished attempt leaves no table PENDING; one that did would count against the
     * coverage rather than disappear from it.
     */
    static ItemCounts counts(Map<String, Object> summary, @Nullable String firstError) {
        return new ItemCounts(ItemCounts.count(summary, "tables"), ItemCounts.count(summary, "described"),
                ItemCounts.count(summary, "failed"), ItemCounts.count(summary, "skipped"), firstError);
    }

    // ---------------------------------------------------------------- planning

    /**
     * A real or image table is described once every page has rows and the header is readable. Its
     * stored description is kept when it was written from the same content and the run's refresh
     * does not mark it as outdated; a FAILED or PENDING one is tried again.
     *
     * @param complete every page of the table has rows, from MinerU or from step 310
     */
    static DescriptionPlan plan(TableCandidate c, NormalizedTable grid, boolean complete, @Nullable Saved saved,
                                String sha, Refresh refresh, String model) {
        return switch (c.category()) {
            case REAL_COMPLETE, REAL_INCOMPLETE, IMAGE_TABLE -> {
                if (!complete) {
                    yield new DescriptionPlan.Skip(SkipReason.INCOMPLETE);
                }
                if (grid.rows().isEmpty()) {
                    yield new DescriptionPlan.Skip(SkipReason.NO_ROWS);
                }
                if (grid.headerCollapsed()) {
                    yield new DescriptionPlan.Skip(SkipReason.HEADER_COLLAPSED);
                }
                boolean keep = saved != null && saved.contentSha256().equals(sha)
                        && saved.status() == TableRepository.Status.DESCRIBED
                        && !refresh.redo(saved.model(), saved.promptVersion(), saved.describedAt(), model,
                        TableDescriber.PROMPT_VERSION);
                yield keep ? new DescriptionPlan.Keep() : new DescriptionPlan.Pending();
            }
            case DRAWING, LAYOUT -> new DescriptionPlan.Skip(SkipReason.NOT_A_DATA_TABLE);
        };
    }

    private NewTable newTable(TableCandidate c, NormalizedTable grid) {
        Caption caption = Caption.parse(c.caption());
        String label = caption.kind() == null || caption.number() == null ? null
                : (caption.kind() == Caption.Kind.TABLE ? "Table " : "Figure ") + caption.number();
        List<TableCandidate.Part> parts = c.parts();
        return new NewTable(
                parts.stream().map(TableCandidate.Part::elementIndex).toList(),
                c.category(), label, c.caption(), c.sectionPath(),
                parts.getFirst().pageIdx(), parts.getLast().pageIdx(), c.pages(),
                c.figure() == null ? null : c.figure().elementIndex(),
                grid, contentSha256(c, grid));
    }

    /** Hash of what a description is written from, so an unchanged table keeps its description. */
    String contentSha256(TableCandidate c, NormalizedTable grid) {
        List<Object> content = List.of(
                c.caption() == null ? "" : c.caption(),
                c.sectionPath() == null ? "" : c.sectionPath(),
                grid.titles(),
                grid.columns(),
                grid.rows().stream().map(NormalizedTable.Row::cells).toList());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsString(content).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every Java runtime", e);
        }
    }

    /** Every table unit of the structure by the element index of its first part, the key the classifier uses. */
    static Map<Integer, Unit.Table> tablesByElement(StructuredDocument doc) {
        Map<Integer, Unit.Table> out = new HashMap<>();
        for (StructuredDocument.SectionPath path : doc.sections()) {
            for (Unit unit : path.section().units()) {
                if (unit instanceof Unit.Table t) {
                    out.put(t.refs().getFirst().elementIndex(), t);
                }
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- describing

    /**
     * Describes the tables concurrently and waits for all of them.
     *
     * @return null when every table has a stored result; otherwise the Retry that stops the step
     */
    private @Nullable StepResult describeAll(RunContext ctx, List<ToDescribe> todo, TimeoutStreak timeouts,
                                            StepProgress.Tracker tracker) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(todo.size());
            for (ToDescribe t : todo) {
                futures.add(pool.submit(() -> {
                    describeOne(ctx, t, timeouts, tracker);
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
                        case LlmException.TimedOut t -> StepResult.retry("Chat model timing out: " + t.getMessage());
                        case LlmException.Unavailable u ->
                                StepResult.paused(ModelService.CHAT, "Chat model unavailable: " + u.getMessage());
                        case CancellationException c -> throw c;
                        case RuntimeException r -> throw r;
                        case Throwable t -> StepResult.retry(t.toString());
                    };
                } catch (InterruptedException ie) {
                    pool.shutdownNow();
                    Thread.currentThread().interrupt();
                    throw new CancellationException("Interrupted while describing tables");
                }
            }
        }
        return null;
    }

    /**
     * Describes one table, stores the result, and counts it. Problems with this table alone are
     * stored, not thrown: an unusable answer, or a call that timed out (a streak of those stops the
     * step, see {@link TimeoutStreak}). A table that stops the step (model down, lease lost) is not
     * counted, and the model's error is given the table's name, so the step's error says where it
     * stopped.
     */
    private void describeOne(RunContext ctx, ToDescribe t, TimeoutStreak timeouts, StepProgress.Tracker tracker) {
        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        String item = t.item().label();
        long start = System.nanoTime();
        TableDescriber.Outcome outcome;
        try {
            outcome = describer.describe(t.input());
            timeouts.answered();
        } catch (LlmException.TimedOut timedOut) {
            List<FailedCall> calls = timeouts.timedOut(timedOut, item + " [" + t.item().key() + "]");
            // The duration includes any wait for a call permit; the message has the call's own time.
            outcome = new TableDescriber.Failure("Timed out: " + timedOut.getMessage(), describer.model(),
                    (System.nanoTime() - start) / 1_000_000, null, calls);
        } catch (LlmException.Unavailable u) {
            throw new LlmException.Unavailable(item + " [" + t.item().key() + "]: " + u.getMessage(), u);
        } catch (LlmException.Rejected | IllegalArgumentException e) {
            LOG.warn("Run {}: {} failed: {}", ctx.runId(), item, e.getMessage());
            tables.saveFailure(ctx.runId(), t.tableId(), t.item(), e.getMessage());
            tracker.failed(item);
            return;
        }
        switch (outcome) {
            case TableDescriber.Result r -> {
                tables.saveDescription(ctx.runId(), t.tableId(), t.item(), r);
                tracker.done(item);
            }
            case TableDescriber.Failure f -> {
                LOG.warn("Run {}: {} [{}] failed after {} ms ({} calls recorded), continuing with the next table: {}",
                        ctx.runId(), item, t.item().key(), f.durationMs(), f.calls().size(), f.error());
                tables.saveFailure(ctx.runId(), t.tableId(), t.item(), f);
                tracker.failed(item);
            }
        }
    }

    /** "Table 7-83 (213 rows, page 7-194)": the caption's label, else the first page, for the progress view. */
    static String item(TableDescriber.Input in) {
        Caption caption = Caption.parse(in.caption());
        String name = caption.kind() != null && caption.number() != null
                ? (caption.kind() == Caption.Kind.TABLE ? "Table " : "Figure ") + caption.number()
                : "Uncaptioned table";
        String page = in.pages().isEmpty() ? "" : ", page " + in.pages().getFirst();
        return name + " (" + in.table().rows().size() + " rows" + page + ")";
    }
}
