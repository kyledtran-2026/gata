package net.peaxy.gata.intake.embedding.chunk;

import net.peaxy.gata.intake.embedding.chunk.ChunkEmbeddingRepository.PendingVector;
import net.peaxy.gata.intake.embedding.space.CheckContext;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceException;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceRepository.CheckRow;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import net.peaxy.gata.intake.embedding.token.TokenCounter;
import net.peaxy.gata.intake.ingestion.step.StepProgress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Embeds every vector active chunks lack in a space, their content and their questions: what a new
 * model's BUILDING space needs before it can be activated, and what an ACTIVE space needs after a
 * run's step 700 failed.
 *
 * <p>Runs in the request, page by page, with a canary check first. One backfill per instance at a
 * time: a second request is refused rather than queued, so two never send the same inputs.
 */
@Service
public class EmbeddingBackfillService {

    private static final Logger LOG = LoggerFactory.getLogger(EmbeddingBackfillService.class);

    /** Vectors read per page; each page is embedded in batches of batch-size. */
    static final int PAGE = 512;

    /**
     * @param embedded  vectors stored by this backfill
     * @param remaining vectors active chunks and their questions still lack (0 unless some were added meanwhile)
     */
    public record Result(short spaceId, String space, String checkId, int embedded, long inputTokens, long durationMs,
                         long remaining) {
    }

    private final EmbeddingSpaceService spaces;
    private final ChunkEmbeddingRepository repository;
    private final ChunkEmbedder embedder;
    private final TokenCounter tokens;
    private final AtomicBoolean running = new AtomicBoolean();

    public EmbeddingBackfillService(EmbeddingSpaceService spaces, ChunkEmbeddingRepository repository,
                                    ChunkEmbedder embedder, TokenCounter tokens) {
        this.spaces = spaces;
        this.repository = repository;
        this.embedder = embedder;
        this.tokens = tokens;
    }

    public Result backfill(short spaceId) {
        if (!running.compareAndSet(false, true)) {
            throw new EmbeddingSpaceException.InvalidState("A backfill is already running on this instance");
        }
        try {
            long start = System.nanoTime();
            EmbeddingSpace space = spaces.get(spaceId);
            if (space.status() == EmbeddingSpace.SpaceStatus.RETIRED) {
                throw new EmbeddingSpaceException.InvalidState("Embedding space " + spaceId + " is RETIRED");
            }
            CheckRow check = spaces.requirePassingCheck(spaceId, CheckContext.BACKFILL); // also refuses another model's space
            int budget = space.budget(tokens);
            String spaceTokenizer = space.spec().tokenizerSha256();
            int embedded = 0;
            long inputTokens = 0;
            for (List<PendingVector> page = page(spaceId, spaceTokenizer); !page.isEmpty();
                 page = page(spaceId, spaceTokenizer)) {
                String oversized = EmbeddingStepHandler.oversized(page, budget);
                if (oversized != null) {
                    throw new EmbeddingSpaceException.InvalidState(oversized);
                }
                ChunkEmbedder.Result r = embedder.embed(space, page, StepProgress.Tracker.NONE, () -> true);
                if (r.embedded() == 0) {
                    break; // every insert conflicted: step 700 is storing the same vectors; leave the rest to it
                }
                embedded += r.embedded();
                inputTokens += r.inputTokens();
                LOG.info("Backfill of embedding space {} ({}): {} vectors so far", space.id(), space.name(), embedded);
            }
            long remaining = spaces.missingActiveVectors(spaceId);
            long ms = (System.nanoTime() - start) / 1_000_000;
            LOG.info("Backfill of embedding space {} ({}) done: {} vectors, {} tokens, {} ms, {} vectors of active chunks"
                    + " and questions still missing", space.id(), space.name(), embedded, inputTokens, ms, remaining);
            return new Result(space.id(), space.name(), check.id().toString(), embedded, inputTokens, ms, remaining);
        } finally {
            running.set(false);
        }
    }

    private List<PendingVector> page(short spaceId, String spaceTokenizer) {
        return repository.pendingActive(spaceId, PAGE).stream().map(v -> v.counted(tokens, spaceTokenizer)).toList();
    }
}
