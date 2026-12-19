package net.peaxy.gata.intake.context;

import net.peaxy.gata.core.embedding.EmbeddingSpec;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.chunking.ChunkText;
import net.peaxy.gata.intake.chunking.GenerationStatus;
import net.peaxy.gata.intake.embedding.EmbeddingProperties;
import net.peaxy.gata.intake.embedding.token.TokenCounter;
import net.peaxy.gata.intake.ingestion.RunRefreshRepository;
import net.peaxy.gata.intake.ingestion.step.ItemCounts;
import net.peaxy.gata.intake.ingestion.step.ModelService;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.StepHandler;
import net.peaxy.gata.intake.ingestion.step.StepProgress;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import net.peaxy.gata.intake.llm.failure.ItemFailureProperties;
import net.peaxy.gata.intake.llm.failure.ItemLabels;
import net.peaxy.gata.intake.llm.failure.ItemRef;
import net.peaxy.gata.intake.llm.failure.TimeoutStreak;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Step 500: a one-sentence context line for each selected chunk, written by the chat model and
 * placed on its own row at the end of the chunk's header, so it is embedded and keyword-indexed
 * with the chunk ("Steps 8 to 14 of removing the PME hinge assembly of the LS4 platform").
 *
 * <ol>
 * <li><b>Off</b> ({@code gata.context.enabled=false}, the default): every line the run has is
 *     removed and the headers go back to what step 400 wrote.</li>
 * <li><b>Plan.</b> {@link ContextPlan}: keep, remove, or get a line per chunk.</li>
 * <li><b>Reuse.</b> A chunk whose base header and text match a chunk of an earlier run of the
 *     document gets a copy of its line, unless an ALL refresh asks for new ones: a re-run of an
 *     unchanged document calls no model, and its embedded text, and so its vectors and questions,
 *     stay the same.</li>
 * <li><b>Generate</b> the rest on virtual threads behind the generator's semaphore. Each line is
 *     stored as it returns, with the chunk's new header, embed hash, and token count.</li>
 * </ol>
 *
 * <p>A changed header deletes the chunk's CONTENT vectors, so step 700 embeds it again; a refresh
 * from step 500 of a finished run therefore re-embeds exactly the chunks whose line changed.
 *
 * <p><b>Errors.</b> A chat server that is down stops the step with Retry; stored lines stay, and
 * the error names the chunk it was on. An unusable answer, or a call that timed out, is stored as
 * FAILED, the chunk keeps its plain header, and the next execution tries it again;
 * {@code gata.llm.items.max-consecutive-timeouts} chunks in a row timing out stop the step instead
 * ({@link TimeoutStreak}). The failed calls are stored in
 * gata_llm_failures under the chunk ({@link ItemLabels#chunk}), so they can be read through the
 * failure API and sent again. A line that would take the chunk past the embedding model's input
 * limit is not used; that is a limit of the chunk, not a failed call, so nothing is recorded for it.
 */
@Component
public class ChunkContextStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ChunkContextStepHandler.class);

    static final Step STEP = Step.CONTEXT_LINES;

    private final ChunkContextRepository repository;
    private final ContextGenerator generator;
    private final ContextProperties props;
    private final RunRefreshRepository refreshes;
    private final TokenCounter tokens;
    private final EmbeddingProperties embedding;
    private final StepProgress progress;
    private final ItemFailureProperties itemFailures;

    public ChunkContextStepHandler(ChunkContextRepository repository, ContextGenerator generator, ContextProperties props,
                                   RunRefreshRepository refreshes, TokenCounter tokens, EmbeddingProperties embedding,
                                   StepProgress progress, ItemFailureProperties itemFailures) {
        this.repository = repository;
        this.generator = generator;
        this.props = props;
        this.refreshes = refreshes;
        this.tokens = tokens;
        this.embedding = embedding;
        this.progress = progress;
        this.itemFailures = itemFailures;
    }

    @Override
    public Step step() {
        return STEP;
    }

    /** Counters shared by the generating threads. */
    private static final class Counts {
        final AtomicLong generated = new AtomicLong();
        final AtomicLong failed = new AtomicLong();
        final AtomicLong tooLong = new AtomicLong();
        final AtomicLong headersChanged = new AtomicLong();
        final AtomicLong outputTokens = new AtomicLong();
        final AtomicLong modelMs = new AtomicLong();
        final TimeoutStreak timeouts;

        Counts(int maxConsecutiveTimeouts) {
            this.timeouts = new TimeoutStreak(maxConsecutiveTimeouts);
        }
    }

    @Override
    public StepResult execute(RunContext ctx) {
        long start = System.nanoTime();
        Refresh refresh = refreshes.forRun(ctx.runId());
        String model = generator.model();
        List<ContextPlan.Chunk> chunks = repository.chunks(ctx.runId(), tokens::count);
        ContextPlan.Plan plan = ContextPlan.of(chunks, props, refresh, model,
                ContextPrompt.VERSION);
        Counts counts = new Counts(itemFailures.maxConsecutiveTimeouts());

        for (ContextPlan.Chunk c : plan.restore()) {
            String header = c.baseHeader();
            if (repository.restore(c, ChunkText.embedSha256(header, c.text()), count(header, c.text()))) {
                counts.headersChanged.incrementAndGet();
            }
        }

        List<ContextPlan.Todo> todo = new ArrayList<>(plan.todo());
        int reused = 0;
        if (refresh.mode() != Refresh.Mode.ALL) {
            Map<UUID, ChunkContextRepository.Reusable> copies =
                    repository.reusable(ctx.documentId(), todo, model, ContextPrompt.VERSION);
            List<ContextPlan.Todo> rest = new ArrayList<>();
            for (ContextPlan.Todo t : todo) {
                ChunkContextRepository.Reusable copy = copies.get(t.chunk().chunkId());
                if (copy == null) {
                    rest.add(t);
                    continue;
                }
                store(ctx, t, GenerationStatus.DONE, copy.context(), null, copy.sourceChunkId(), 0, null, model, counts,
                        List.of());
                reused++;
            }
            todo = rest;
        }

        StepProgress.Tracker tracker = progress.start(ctx.runId(), STEP, todo.size());
        StepResult stopped = generateAll(ctx, todo, model, tracker, counts);
        if (stopped != null) {
            return stopped;
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("enabled", props.enabled());
        details.put("model", model);
        details.put("promptVersion", ContextPrompt.VERSION);
        details.put("kinds", props.kinds());
        details.put("selected", plan.selected());
        details.put("kept", plan.keep().size());
        details.put("reused", reused);
        details.put("generated", counts.generated.get());
        details.put("failed", counts.failed.get());
        details.put("timedOut", counts.timeouts.count());
        details.put("tooLong", counts.tooLong.get());
        details.put("redone", plan.redone());
        details.put("removed", plan.restore().size());
        details.put("headersChanged", counts.headersChanged.get());
        details.put("lines", repository.lines(ctx.runId()));
        details.put("outputTokens", counts.outputTokens.get());
        details.put("modelMs", counts.modelMs.get());
        details.put("durationMs", (System.nanoTime() - start) / 1_000_000);
        LOG.info("Run {}: context lines {} (selected {}, kept {}, reused {}, generated {}, failed {}, removed {})",
                ctx.runId(), props.enabled() ? "on" : "off", plan.selected(), plan.keep().size(), reused,
                counts.generated.get(), counts.failed.get(), plan.restore().size());
        // Chunks the settings leave out (kind, length, or lines turned off) are skipped on purpose.
        long failed = repository.failedLines(ctx.runId());
        return StepResult.done(details, new ItemCounts(chunks.size(), repository.lines(ctx.runId()), failed,
                chunks.size() - plan.selected(), failed == 0 ? null : repository.firstError(ctx.runId())));
    }

    /** @return null when every chunk has its line stored; otherwise the Retry that stops the step */
    private @Nullable StepResult generateAll(RunContext ctx, List<ContextPlan.Todo> todo, String model,
                                   StepProgress.Tracker tracker, Counts counts) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(todo.size());
            for (ContextPlan.Todo t : todo) {
                futures.add(pool.submit(() -> {
                    generateOne(ctx, t, model, tracker, counts);
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (ExecutionException ee) {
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
                    throw new CancellationException("Interrupted while writing context lines");
                }
            }
        }
        return null;
    }

    private void generateOne(RunContext ctx, ContextPlan.Todo t, String model, StepProgress.Tracker tracker,
                             Counts counts) {
        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        ContextGenerator.Outcome outcome;
        long start = System.nanoTime();
        try {
            outcome = generator.generate(new ContextGenerator.Input(t.baseHeader(), t.opening(), t.chunk().text()));
            counts.timeouts.answered();
        } catch (LlmException.TimedOut timedOut) {
            // One timeout is this chunk's; a streak of them stops the step (TimeoutStreak).
            List<FailedCall> calls = counts.timeouts.timedOut(timedOut, label(t) + " [" + t.chunk().chunkId() + "]");
            // The duration includes any wait for a call permit; the message has the call's own time.
            outcome = new ContextGenerator.Failure("Timed out: " + timedOut.getMessage(),
                    (System.nanoTime() - start) / 1_000_000, calls);
        } catch (LlmException.Unavailable u) {
            // The step stops; its error says which chunk it was on.
            throw new LlmException.Unavailable(label(t) + " [" + t.chunk().chunkId() + "]: " + u.getMessage(), u);
        }
        if (!ctx.leaseHeld().getAsBoolean()) {
            throw new CancellationException("Lease lost");
        }
        counts.modelMs.addAndGet(outcome.durationMs());
        String item = "chunk " + t.chunk().ordinal();
        switch (outcome) {
            case ContextGenerator.Result r -> {
                if (r.outputTokens() != null) {
                    counts.outputTokens.addAndGet(r.outputTokens());
                }
                if (store(ctx, t, GenerationStatus.DONE, r.context(), null, null, r.durationMs(), r.outputTokens(), model,
                        counts, List.of())) {
                    counts.generated.incrementAndGet();
                    tracker.done(item);
                } else {
                    tracker.failed(item);
                }
            }
            case ContextGenerator.Failure f -> {
                store(ctx, t, GenerationStatus.FAILED, null, f.error(), null, f.durationMs(), null, model, counts, f.calls());
                counts.failed.incrementAndGet();
                LOG.warn("Run {}: context line for {} [{}] failed ({} calls recorded): {}", ctx.runId(), label(t),
                        t.chunk().chunkId(), f.calls().size(), f.error());
                tracker.failed(item);
            }
        }
    }

    /**
     * Stores the line with the chunk's new header. A line that would take the embedded text past
     * the model's input limit is stored as FAILED and the base header is kept; it has no failed
     * call, so it has no failure records.
     *
     * @param failedCalls the calls that failed, for a FAILED line from the model
     * @return whether the line was stored as DONE
     */
    private boolean store(RunContext ctx, ContextPlan.Todo t, GenerationStatus status, @Nullable String context,
                          @Nullable String error, @Nullable UUID reusedFrom, long durationMs,
                          @Nullable Integer outputTokens, String model, Counts counts, List<FailedCall> failedCalls) {
        String header = ContextPlan.header(t.baseHeader(), context);
        int headerTokens = count(header, t.chunk().text());
        if (context != null && headerTokens > budget()) {
            counts.tooLong.incrementAndGet();
            status = GenerationStatus.FAILED;
            error = "context line would take the chunk to " + headerTokens + " tokens, over the model's " + budget();
            context = null;
            header = t.baseHeader();
            headerTokens = count(header, t.chunk().text());
        }
        if (repository.store(ctx.runId(), t, status, context, model, ContextPrompt.VERSION, error, reusedFrom, durationMs,
                outputTokens, header, ChunkText.embedSha256(header, t.chunk().text()), headerTokens,
                ItemRef.chunk(t.chunk().chunkId(), label(t)), failedCalls)) {
            counts.headersChanged.incrementAndGet();
        }
        return status == GenerationStatus.DONE;
    }

    /** The chunk as errors and failure records name it, with the header step 400 wrote. */
    private static String label(ContextPlan.Todo t) {
        return ItemLabels.chunk(t.chunk().ordinal(), t.baseHeader(), t.chunk().text());
    }

    private int count(String header, String text) {
        return tokens.count(ChunkText.embedText(header, text));
    }

    /** As step 400 computes it: the model's input limit, less special tokens and the document template's text. */
    private int budget() {
        String templateText = embedding.documentTemplate().replace(EmbeddingSpec.TEXT, "");
        return embedding.maxInputTokens() - embedding.specialTokens() - tokens.count(templateText);
    }
}
