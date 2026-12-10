package local.kdt.gata.embedding.chunk;

import local.kdt.gata.embedding.chunk.ChunkEmbeddingRepository.PendingChunk;
import local.kdt.gata.embedding.chunk.ChunkEmbeddingRepository.RunRecord;
import local.kdt.gata.embedding.space.CheckContext;
import local.kdt.gata.embedding.space.EmbeddingSpace;
import local.kdt.gata.embedding.space.EmbeddingSpaceException;
import local.kdt.gata.embedding.space.EmbeddingSpaceRepository.CheckRow;
import local.kdt.gata.embedding.space.EmbeddingSpaceService;
import local.kdt.gata.embedding.token.TokenCounter;
import local.kdt.gata.ingestion.RunRefreshRepository;
import local.kdt.gata.ingestion.step.Refresh;
import local.kdt.gata.ingestion.step.RunContext;
import local.kdt.gata.ingestion.step.StepHandler;
import local.kdt.gata.ingestion.step.StepProgress;
import local.kdt.gata.ingestion.step.StepResult;
import local.kdt.gata.llm.LlmException;
import local.kdt.gata.version.AppVersion;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Step 70: embed the run's chunks into the configured model's embedding space.
 *
 * <ol>
 * <li><b>Space.</b> The configured model's space, registered here if startup could not (server
 *     down in WARN mode). A BUILDING space of another model is not served by this instance and is
 *     skipped: the backfill fills it, and activating it is refused while chunks lack vectors there.</li>
 * <li><b>Canary check.</b> Before anything is stored. A server that no longer reproduces the space's
 *     vectors (other weights, quantization, server version) fails the step: retrying cannot fix it,
 *     and storing its vectors would mix two models in one space.</li>
 * <li><b>Refresh.</b> Vectors of a space do not go stale: its identity is fixed and the canary check
 *     proves the server. A refresh ALL deletes the run's vectors stored before it was requested and
 *     embeds them again without reuse; STALE and FAILED keep every vector.</li>
 * <li><b>Reuse.</b> Chunks whose embedded text matches an earlier chunk of the document get that
 *     chunk's vector, so a re-run of an unchanged document makes no model calls.</li>
 * <li><b>Embed.</b> The rest, batch by batch, each batch stored as it returns ({@link ChunkEmbedder}).</li>
 * <li><b>Record.</b> gata_run_embeddings: the check passed, the build, and the counts.</li>
 * </ol>
 *
 * <p>A chunk over the model's token budget fails the step before any request, naming the chunk:
 * the chunker guarantees the budget, so this is a bug to fix rather than a 400 to retry.
 */
@Component
public class EmbeddingStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(EmbeddingStepHandler.class);

    static final int STEP_ID = 70;

    private final EmbeddingSpaceService spaces;
    private final ChunkEmbeddingRepository repository;
    private final ChunkEmbedder embedder;
    private final RunRefreshRepository refreshes;
    private final TokenCounter tokens;
    private final StepProgress progress;
    private final AppVersion version;

    public EmbeddingStepHandler(EmbeddingSpaceService spaces, ChunkEmbeddingRepository repository, ChunkEmbedder embedder,
                                RunRefreshRepository refreshes, TokenCounter tokens, StepProgress progress,
                                AppVersion version) {
        this.spaces = spaces;
        this.repository = repository;
        this.embedder = embedder;
        this.refreshes = refreshes;
        this.tokens = tokens;
        this.progress = progress;
        this.version = version;
    }

    @Override
    public int stepId() {
        return STEP_ID;
    }

    @Override
    public StepResult execute(RunContext ctx) {
        Instant started = Instant.now();
        try {
            EmbeddingSpace space = spaces.ensureConfigured().space();
            if (space.status() == EmbeddingSpace.SpaceStatus.RETIRED) {
                return StepResult.fail("The configured embedding model's space " + space.id() + " (" + space.name()
                        + ") is RETIRED; configure the ACTIVE space's model, or restart to make it BUILDING again");
            }
            List<String> skipped = skippedSpaces(space);
            CheckRow check = spaces.requirePassingCheck(space.id(), CheckContext.STEP_70);

            Refresh refresh = refreshes.forRun(ctx.runId());
            int deleted = refresh.mode() == Refresh.Mode.ALL
                    ? repository.deleteBefore(ctx.runId(), space.id(), refresh.requestedAt()) : 0;
            int kept = repository.counts(ctx.runId(), space.id())[1];
            int reused = refresh.mode() == Refresh.Mode.ALL ? 0 : repository.copyReusable(ctx.runId(), space.id());

            List<PendingChunk> pending = repository.pending(ctx.runId(), space.id());
            String oversized = oversized(pending, space.budget(tokens), space.spec().tokenizerSha256(), tokens);
            if (oversized != null) {
                return StepResult.fail(oversized);
            }
            StepProgress.Tracker tracker = progress.start(ctx.runId(), STEP_ID, embedder.batches(pending.size()));
            ChunkEmbedder.Result result = embedder.embed(space, pending, tracker, ctx.leaseHeld());

            int[] counts = repository.counts(ctx.runId(), space.id());
            if (counts[1] < counts[0]) {
                // A chunk without a vector after a full attempt: step 30 replaced the chunks meanwhile.
                return StepResult.retry((counts[0] - counts[1]) + " of " + counts[0] + " chunks still have no vector"
                        + " in embedding space " + space.id() + "; the chunks changed during the attempt");
            }
            Instant finished = Instant.now();
            int embedded = counts[1] - reused - kept;
            repository.record(new RunRecord(ctx.runId(), space.id(), check.id(), version.version(), started, finished,
                    counts[0], counts[1], embedded, reused, kept, result.inputTokens()));

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("space", space.id() + " " + space.name());
            details.put("spaceStatus", space.status().name());
            details.put("chunks", counts[0]);
            details.put("embedded", embedded);
            details.put("reused", reused);
            details.put("kept", kept);
            details.put("deletedForRefresh", deleted);
            details.put("inputTokens", result.inputTokens());
            details.put("canaryMinCosine", check.minCosine());
            if (!skipped.isEmpty()) {
                details.put("skippedSpaces", skipped);
            }
            details.put("durationMs", finished.toEpochMilli() - started.toEpochMilli());
            LOG.info("Run {}: {} chunks in embedding space {} ({}): {} embedded, {} reused, {} kept, {} tokens",
                    ctx.runId(), counts[0], space.id(), space.name(), embedded, reused, kept, result.inputTokens());
            return StepResult.done(details);
        } catch (LlmException e) {
            return switch (e) {
                case LlmException.Unavailable u -> StepResult.retry("Embedding server unavailable: " + u.getMessage());
                case LlmException.Rejected r -> StepResult.fail("Embedding server rejected the request: " + r.getMessage());
            };
        } catch (EmbeddingSpaceException e) {
            return switch (e) {
                case EmbeddingSpaceException.CanaryMismatch m -> StepResult.fail(m.getMessage());
                case EmbeddingSpaceException.NotFound n -> StepResult.fail(n.getMessage());
                case EmbeddingSpaceException.NotServed n -> StepResult.fail(n.getMessage());
                case EmbeddingSpaceException.InvalidState s -> StepResult.fail(s.getMessage());
                case EmbeddingSpaceException.NotReady r -> StepResult.fail(r.getMessage());
            };
        }
    }

    /**
     * The first chunk over the budget, as a failure message; null when all fit. A chunk counted by
     * another tokenizer than the space's is counted again, because its stored count does not apply.
     */
    static @Nullable String oversized(List<PendingChunk> pending, int budget, String spaceTokenizer, TokenCounter tokens) {
        for (PendingChunk c : pending) {
            int count = c.tokenizerSha256().equals(spaceTokenizer) ? c.tokenCount() : tokens.count(c.embedText());
            if (count > budget) {
                return "Chunk " + c.ordinal() + " has " + count + " tokens, over the embedding model's budget of "
                        + budget + ". Step 30 keeps chunks within the budget, so this is a chunker problem: rerun step 30"
                        + " after fixing it.";
            }
        }
        return null;
    }

    /** Receiving spaces this instance cannot embed in (another model), logged and reported, not failed. */
    private List<String> skippedSpaces(EmbeddingSpace served) {
        List<String> skipped = spaces.receiving().stream()
                .filter(s -> s.id() != served.id())
                .map(s -> s.id() + " " + s.name() + " (" + s.status() + ")")
                .toList();
        if (!skipped.isEmpty()) {
            LOG.info("Embedding spaces {} are not the configured model and get their vectors from a backfill", skipped);
        }
        return skipped;
    }
}
