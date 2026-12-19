package net.peaxy.gata.intake.embedding.chunk;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.embedding.chunk.ChunkEmbeddingRepository.Counts;
import net.peaxy.gata.intake.embedding.chunk.ChunkEmbeddingRepository.PendingVector;
import net.peaxy.gata.intake.embedding.chunk.ChunkEmbeddingRepository.RunRecord;
import net.peaxy.gata.intake.embedding.space.CheckContext;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceException;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceRepository.CheckRow;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import net.peaxy.gata.intake.embedding.token.TokenCounter;
import net.peaxy.gata.intake.ingestion.RunRefreshRepository;
import net.peaxy.gata.intake.ingestion.step.ItemCounts;
import net.peaxy.gata.intake.ingestion.step.ModelService;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.StepHandler;
import net.peaxy.gata.intake.ingestion.step.StepProgress;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.ingestion.step.Steps;
import net.peaxy.gata.intake.version.AppVersion;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Step 700: embed the run's chunks, and the questions step 600 wrote for them, into the configured
 * model's embedding space.
 *
 * <ol>
 * <li><b>Space.</b> The configured model's space, registered here if startup could not (server
 *     down in WARN mode). A BUILDING space of another model is not served by this instance and is
 *     skipped: the backfill fills it, and activating it is refused while vectors are missing there.</li>
 * <li><b>Canary check.</b> Before anything is stored. A server that no longer reproduces the space's
 *     vectors (other weights, quantization, server version) fails the step: retrying cannot fix it,
 *     and storing its vectors would mix two models in one space.</li>
 * <li><b>Refresh.</b> Vectors of a space do not go stale: its identity is fixed and the canary check
 *     proves the server. A refresh ALL deletes the run's vectors stored before it was requested and
 *     embeds them again without reuse; STALE and FAILED keep every vector. A question step 600
 *     regenerated has lost its vector already (trigger gata_chunk_questions_drop_vector), so it is
 *     pending like any new one.</li>
 * <li><b>Reuse.</b> A chunk whose embedded text matches an earlier chunk of the document, and a
 *     question whose text matches any earlier question, get that vector, so a re-run of an
 *     unchanged document makes no model calls.</li>
 * <li><b>Embed.</b> The rest, content and questions in the same batches, each batch stored as it
 *     returns ({@link ChunkEmbedder}).</li>
 * <li><b>Record.</b> gata_run_embeddings: the check passed, the build, and the counts.</li>
 * </ol>
 *
 * <p>An input over the model's token budget fails the step before any request, naming it: the
 * chunker guarantees the budget and questions are a sentence, so this is a bug to fix rather than
 * a 400 to retry.
 */
@Component
public class EmbeddingStepHandler implements StepHandler {

    private static final Logger LOG = LoggerFactory.getLogger(EmbeddingStepHandler.class);

    static final int STEP_ID = Steps.EMBED;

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
            CheckRow check = spaces.requirePassingCheck(space.id(), CheckContext.EMBED_STEP);

            Refresh refresh = refreshes.forRun(ctx.runId());
            int deleted = refresh.mode() == Refresh.Mode.ALL
                    ? repository.deleteBefore(ctx.runId(), space.id(), refresh.requestedAt()) : 0;
            int kept = repository.counts(ctx.runId(), space.id()).vectors();
            int reused = refresh.mode() == Refresh.Mode.ALL ? 0 : repository.copyReusable(ctx.runId(), space.id());

            String spaceTokenizer = space.spec().tokenizerSha256();
            List<PendingVector> pending = repository.pending(ctx.runId(), space.id()).stream()
                    .map(v -> v.counted(tokens, spaceTokenizer))
                    .toList();
            String oversized = oversized(pending, space.budget(tokens));
            if (oversized != null) {
                return StepResult.fail(oversized);
            }
            StepProgress.Tracker tracker = progress.start(ctx.runId(), STEP_ID, embedder.batches(pending.size()));
            ChunkEmbedder.Result result = embedder.embed(space, pending, tracker, ctx.leaseHeld());

            Counts counts = repository.counts(ctx.runId(), space.id());
            if (!counts.complete()) {
                // Something without a vector after a full attempt: step 400 or 600 replaced it meanwhile.
                return StepResult.retry("After the attempt " + (counts.chunks() - counts.contentVectors()) + " of "
                        + counts.chunks() + " chunks and " + (counts.questions() - counts.questionVectors()) + " of "
                        + counts.questions() + " questions still have no vector in embedding space " + space.id()
                        + "; they changed during the attempt");
            }
            Instant finished = Instant.now();
            int embedded = counts.vectors() - reused - kept;
            repository.record(new RunRecord(ctx.runId(), space.id(), check.id(), version.version(), started, finished,
                    counts.chunks(), counts.vectors(), embedded, reused, kept, result.inputTokens(), counts.questions(),
                    counts.questionVectors()));

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("space", space.id() + " " + space.name());
            details.put("spaceStatus", space.status().name());
            details.put("chunks", counts.chunks());
            details.put("questions", counts.questions());
            details.put("vectors", counts.vectors());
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
            LOG.info("Run {}: {} chunks and {} questions in embedding space {} ({}): {} vectors embedded, {} reused,"
                            + " {} kept, {} tokens", ctx.runId(), counts.chunks(), counts.questions(), space.id(),
                    space.name(), embedded, reused, kept, result.inputTokens());
            // The step completes only when every chunk and question has its vector.
            return StepResult.done(details, ItemCounts.allOk(counts.vectors()));
        } catch (LlmException e) {
            return switch (e) {
                case LlmException.TimedOut t -> StepResult.retry("Embedding server timing out: " + t.getMessage());
                case LlmException.Unavailable u ->
                        StepResult.paused(ModelService.EMBEDDING, "Embedding server unavailable: " + u.getMessage());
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
     * The first input over the budget, as a failure message; null when all fit.
     *
     * @param counted pending vectors counted by the space's tokenizer ({@link PendingVector#counted})
     */
    static @Nullable String oversized(List<PendingVector> counted, int budget) {
        for (PendingVector v : counted) {
            if (v.tokenCount() > budget) {
                return v.label() + " has " + v.tokenCount() + " tokens, over the embedding model's budget of " + budget
                        + (v.variant() == EmbeddingSpace.Variant.CONTENT
                        ? ". Step 400 keeps chunks within the budget, so this is a chunker problem: rerun step 400 after"
                        + " fixing it."
                        : ". Questions are at most 300 characters, so this is a step 600 problem: rerun step 600 after"
                        + " fixing it.");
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
