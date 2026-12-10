package local.kdt.gata.embedding.chunk;

import local.kdt.gata.embedding.EmbeddingProperties;
import local.kdt.gata.embedding.EmbeddingService;
import local.kdt.gata.embedding.chunk.ChunkEmbeddingRepository.NewVector;
import local.kdt.gata.embedding.chunk.ChunkEmbeddingRepository.PendingChunk;
import local.kdt.gata.embedding.space.EmbeddingSpace;
import local.kdt.gata.ingestion.step.StepProgress;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Embeds chunks into a space batch by batch, storing each batch as soon as the model returns it.
 * Shared by step 70 and the backfill, so both send exactly the same model inputs.
 *
 * <p>Inputs go through the space's own document template, not the configured one: a space's
 * vectors must all be made the same way. A batch is one request of {@code batch-size} texts; if the
 * server goes down, the batches already stored stay, and the next attempt embeds only what is left.
 */
@Component
public class ChunkEmbedder {

    /** @param inputTokens sum of the embedded chunks' token counts */
    public record Result(int embedded, long inputTokens) {
    }

    private final EmbeddingService embeddings;
    private final ChunkEmbeddingRepository repository;
    private final int batchSize;

    public ChunkEmbedder(EmbeddingService embeddings, ChunkEmbeddingRepository repository, EmbeddingProperties props) {
        this.embeddings = embeddings;
        this.repository = repository;
        this.batchSize = props.batchSize();
    }

    /** Number of batches {@link #embed} sends for {@code chunks} pending chunks, for progress totals. */
    public int batches(int chunks) {
        return (chunks + batchSize - 1) / batchSize;
    }

    /**
     * @param tracker   counts one item per batch, named by its chunk range
     * @param leaseHeld checked before each batch; false stops with CancellationException
     * @throws local.kdt.gata.llm.LlmException from the model server; stored batches stay
     */
    public Result embed(EmbeddingSpace space, List<PendingChunk> pending, StepProgress.Tracker tracker,
                        BooleanSupplier leaseHeld) {
        int embedded = 0;
        long tokens = 0;
        for (int from = 0; from < pending.size(); from += batchSize) {
            if (!leaseHeld.getAsBoolean()) {
                throw new CancellationException("Lease lost");
            }
            List<PendingChunk> batch = pending.subList(from, Math.min(from + batchSize, pending.size()));
            List<float[]> vectors = embeddings.embedInputs(
                    batch.stream().map(c -> space.spec().documentInput(c.embedText())).toList());
            List<NewVector> rows = new ArrayList<>(batch.size());
            for (int i = 0; i < batch.size(); i++) {
                rows.add(new NewVector(batch.get(i).chunkId(), vectors.get(i)));
                tokens += batch.get(i).tokenCount();
            }
            embedded += repository.insert(space.id(), rows);
            tracker.done("chunks " + batch.getFirst().ordinal() + "-" + batch.getLast().ordinal());
        }
        return new Result(embedded, tokens);
    }
}
