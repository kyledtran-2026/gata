package net.peaxy.gata.core.embedding;

import net.peaxy.gata.core.llm.LlmException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EmbeddingVectorChecksTest {

    @Test
    void normalizesToUnitLength() {
        assertArrayEquals(new float[]{0.6f, 0.8f}, EmbeddingClient.normalize(new float[]{3, 4}), 1e-6f);
    }

    @Test
    void rejectsVectorsWithoutDirection() {
        assertThrows(LlmException.Rejected.class, () -> EmbeddingClient.normalize(new float[]{0, 0}));
        assertThrows(LlmException.Rejected.class, () -> EmbeddingClient.normalize(new float[]{1, Float.NaN}));
        assertThrows(LlmException.Rejected.class, () -> EmbeddingClient.checkFinite(new float[]{Float.POSITIVE_INFINITY}));
    }
}