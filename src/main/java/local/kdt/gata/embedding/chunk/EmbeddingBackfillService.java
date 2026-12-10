package local.kdt.gata.embedding.chunk;

import local.kdt.gata.embedding.chunk.ChunkEmbeddingRepository.PendingChunk;
import local.kdt.gata.embedding.space.CheckContext;
import local.kdt.gata.embedding.space.EmbeddingSpace;
import local.kdt.gata.embedding.space.EmbeddingSpaceException;
import local.kdt.gata.embedding.space.EmbeddingSpaceRepository.CheckRow;
import local.kdt.gata.embedding.space.EmbeddingSpaceService;
import local.kdt.gata.embedding.token.TokenCounter;
import local.kdt.gata.ingestion.step.StepProgress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Embeds every active chunk into a space that lacks its vector: what a new model's BUILDING space
 * needs before it can be activated, and what an ACTIVE space needs after a run's step 70 failed.
 *
 * <p>Runs in the request, page by page, with a canary check first. One backfill per instance at a
 * time: a second request is refused rather than queued, so two never send the same chunks.
 */
@Service
public class EmbeddingBackfillService {

    private static final Logger LOG = LoggerFactory.getLogger(EmbeddingBackfillService.class);

    /** Chunks read per page; each page is embedded in batches of batch-size. */
    static final int PAGE = 512;

    /**
     * @param embedded vectors stored by this backfill
     * @param remaining active chunks still without a vector (0 unless chunks were added meanwhile)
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
            int embedded = 0;
            long inputTokens = 0;
            for (List<PendingChunk> page = repository.pendingActive(spaceId, PAGE); !page.isEmpty();
                 page = repository.pendingActive(spaceId, PAGE)) {
                String oversized = EmbeddingStepHandler.oversized(page, budget, space.spec().tokenizerSha256(), tokens);
                if (oversized != null) {
                    throw new EmbeddingSpaceException.InvalidState(oversized);
                }
                ChunkEmbedder.Result r = embedder.embed(space, page, StepProgress.Tracker.NONE, () -> true);
                if (r.embedded() == 0) {
                    break; // every insert conflicted: step 70 is storing the same chunks; leave the rest to it
                }
                embedded += r.embedded();
                inputTokens += r.inputTokens();
                LOG.info("Backfill of embedding space {} ({}): {} vectors so far", space.id(), space.name(), embedded);
            }
            long remaining = spaces.missingActiveVectors(spaceId);
            long ms = (System.nanoTime() - start) / 1_000_000;
            LOG.info("Backfill of embedding space {} ({}) done: {} vectors, {} tokens, {} ms, {} active chunks without a"
                    + " vector", space.id(), space.name(), embedded, inputTokens, ms, remaining);
            return new Result(space.id(), space.name(), check.id().toString(), embedded, inputTokens, ms, remaining);
        } finally {
            running.set(false);
        }
    }
}
