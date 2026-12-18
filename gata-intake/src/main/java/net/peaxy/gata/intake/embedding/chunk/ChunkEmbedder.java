package net.peaxy.gata.intake.embedding.chunk;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.embedding.EmbeddingProperties;
import net.peaxy.gata.intake.embedding.EmbeddingService;
import net.peaxy.gata.intake.embedding.chunk.ChunkEmbeddingRepository.NewVector;
import net.peaxy.gata.intake.embedding.chunk.ChunkEmbeddingRepository.PendingVector;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.ingestion.step.StepProgress;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Embeds pending vectors, chunk content and questions alike, into a space batch by batch, storing
 * each batch as soon as the model returns it. Shared by step 700 and the backfill, so both send
 * exactly the same model inputs.
 *
 * <p>Inputs go through the space's own document template, not the configured one: a space's
 * vectors must all be made the same way. A batch is one request of {@code batch-size} texts; if the
 * server goes down, the batches already stored stay, and the next attempt embeds only what is left.
 */
@Component
public class ChunkEmbedder {

    /** @param inputTokens sum of the embedded inputs' token counts */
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

    /** Number of batches {@link #embed} sends for {@code vectors} pending vectors, for progress totals. */
    public int batches(int vectors) {
        return (vectors + batchSize - 1) / batchSize;
    }

    /**
     * @param pending   counted by the space's tokenizer ({@link PendingVector#counted})
     * @param tracker   counts one item per batch, named by its chunk range
     * @param leaseHeld checked before each batch; false stops with CancellationException
     * @throws LlmException from the model server; stored batches stay
     */
    public Result embed(EmbeddingSpace space, List<PendingVector> pending, StepProgress.Tracker tracker,
                        BooleanSupplier leaseHeld) {
        int embedded = 0;
        long tokens = 0;
        for (int from = 0; from < pending.size(); from += batchSize) {
            if (!leaseHeld.getAsBoolean()) {
                throw new CancellationException("Lease lost");
            }
            List<PendingVector> batch = pending.subList(from, Math.min(from + batchSize, pending.size()));
            List<float[]> vectors = embeddings.embedInputs(
                    batch.stream().map(v -> space.spec().documentInput(v.embedText())).toList());
            List<NewVector> rows = new ArrayList<>(batch.size());
            for (int i = 0; i < batch.size(); i++) {
                PendingVector v = batch.get(i);
                rows.add(new NewVector(v.chunkId(), v.variant(), v.variantNo(), vectors.get(i)));
                tokens += v.tokenCount();
            }
            embedded += repository.insert(space.id(), rows);
            tracker.done("chunks " + batch.getFirst().ordinal() + "-" + batch.getLast().ordinal());
        }
        return new Result(embedded, tokens);
    }
}
