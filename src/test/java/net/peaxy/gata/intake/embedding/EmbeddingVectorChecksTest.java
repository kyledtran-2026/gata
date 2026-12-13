package net.peaxy.gata.intake.embedding;

import net.peaxy.gata.intake.llm.LlmException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EmbeddingVectorChecksTest {

    @Test
    void normalizesToUnitLength() {
        assertArrayEquals(new float[]{0.6f, 0.8f}, EmbeddingService.normalize(new float[]{3, 4}), 1e-6f);
    }

    @Test
    void rejectsVectorsWithoutDirection() {
        assertThrows(LlmException.Rejected.class, () -> EmbeddingService.normalize(new float[]{0, 0}));
        assertThrows(LlmException.Rejected.class, () -> EmbeddingService.normalize(new float[]{1, Float.NaN}));
        assertThrows(LlmException.Rejected.class, () -> EmbeddingService.checkFinite(new float[]{Float.POSITIVE_INFINITY}));
    }
}
