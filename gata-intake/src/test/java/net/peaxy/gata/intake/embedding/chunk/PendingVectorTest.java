package net.peaxy.gata.intake.embedding.chunk;

import net.peaxy.gata.intake.embedding.chunk.ChunkEmbeddingRepository.PendingVector;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace.Variant;
import net.peaxy.gata.intake.embedding.token.TokenCounter;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class PendingVectorTest {

    private static final String SPACE_TOKENIZER = "a".repeat(64);
    private final AtomicInteger counted = new AtomicInteger();
    /** One token per word, and a record of how often it was asked. */
    private final TokenCounter tokens = text -> {
        counted.incrementAndGet();
        return text.split("\\s+").length;
    };

    @Test
    void aChunkCountedByTheSpaceTokenizerKeepsItsCount() {
        PendingVector content = new PendingVector(UUID.randomUUID(), Variant.CONTENT, 0, 4, "a b c", 99, SPACE_TOKENIZER);

        assertThat(content.counted(tokens, SPACE_TOKENIZER)).isSameAs(content);
        assertThat(counted).hasValue(0);
    }

    @Test
    void aQuestionIsCountedBeforeItIsEmbedded() {
        PendingVector question = new PendingVector(UUID.randomUUID(), Variant.QUESTION, 2, 4,
                "What does BYPASS DN OT do?", 0, "");

        PendingVector c = question.counted(tokens, SPACE_TOKENIZER);

        assertThat(c.tokenCount()).isEqualTo(6);
        assertThat(c.tokenizerSha256()).isEqualTo(SPACE_TOKENIZER);
        assertThat(c.variant()).isEqualTo(Variant.QUESTION);
        assertThat(c.variantNo()).isEqualTo(2);
    }

    @Test
    void aChunkCountedByAnotherTokenizerIsCountedAgain() {
        PendingVector content = new PendingVector(UUID.randomUUID(), Variant.CONTENT, 0, 4, "a b c", 99, "b".repeat(64));

        assertThat(content.counted(tokens, SPACE_TOKENIZER).tokenCount()).isEqualTo(3);
    }

    @Test
    void anInputOverTheBudgetIsNamed() {
        UUID chunk = UUID.randomUUID();
        List<PendingVector> pending = List.of(
                new PendingVector(chunk, Variant.CONTENT, 0, 7, "x", 100, SPACE_TOKENIZER),
                new PendingVector(chunk, Variant.QUESTION, 3, 7, "y", 200, SPACE_TOKENIZER));

        assertThat(EmbeddingStepHandler.oversized(pending, 150))
                .startsWith("Question 3 of chunk 7 has 200 tokens")
                .contains("step 600 problem");
        assertThat(EmbeddingStepHandler.oversized(pending, 50)).startsWith("Chunk 7 has 100 tokens");
        assertThat(EmbeddingStepHandler.oversized(pending, 500)).isNull();
    }
}
