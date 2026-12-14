package net.peaxy.gata.intake.embedding;

import net.peaxy.gata.core.embedding.EmbeddingSpec;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmbeddingPropertiesTest {

    static final String QWEN_QUERY = "Instruct: {instruction}\nQuery:{query}";

    static EmbeddingProperties props(String revision, String documentTemplate, String queryTemplate, String canary,
                                     String defaultInstruction, double minCosine) {
        return new EmbeddingProperties(URI.create("http://10.0.5.111:8001/v1/"), " ", "Qwen3-Embedding-0.6B",
                "Qwen/Qwen3-Embedding-0.6B", revision, 1024, EmbeddingSpec.Pooling.LAST_TOKEN, true, 8192, 1,
                Path.of("deploy/models/Qwen3-Embedding-0.6B/tokenizer.json"), documentTemplate, queryTemplate,
                canary, defaultInstruction, minCosine, 32, 3, Duration.ofSeconds(2), Duration.ofSeconds(10),
                Duration.ofSeconds(60));
    }

    static EmbeddingProperties qwen() {
        return props("abc123", "{text}", QWEN_QUERY, "Given a question, retrieve passages that answer it", null, 0.999);
    }

    @Test
    void normalizesUrlAndBlankApiKey() {
        EmbeddingProperties p = qwen();
        assertEquals(URI.create("http://10.0.5.111:8001/v1"), p.url());
        assertNull(p.apiKey());
    }

    @Test
    void missingRevisionSaysWhatToSet() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> props(" ", "{text}", QWEN_QUERY, null, null, 0.999));
        assertTrue(e.getMessage().contains("LLM_EMBEDDING_MODEL_REVISION"));
    }

    @Test
    void projectsWithoutInstructionGetTheDefault() {
        EmbeddingProperties p = qwen();
        assertEquals(EmbeddingProperties.NEUTRAL_INSTRUCTION, p.querySpec(null).instruction());
        assertEquals(EmbeddingProperties.NEUTRAL_INSTRUCTION, p.querySpec("  ").instruction());
        assertEquals("Find maintenance steps", p.querySpec("Find maintenance steps").instruction());
    }

    @Test
    void specCarriesIdentityOnly() {
        EmbeddingSpec spec = qwen().spec("a".repeat(64));
        assertEquals("Qwen/Qwen3-Embedding-0.6B", spec.modelId());
        assertEquals("abc123", spec.modelRevision());
        assertEquals(1024, spec.dimension());
        assertEquals("{text}", spec.documentTemplate());
    }

    @Test
    void rejectsBadTemplatesAndThresholds() {
        assertThrows(IllegalArgumentException.class, () -> props("r", "passage:", QWEN_QUERY, null, null, 0.999));
        assertThrows(IllegalArgumentException.class, () -> props("r", "{text}", "Instruct: {instruction}", null, null, 0.999));
        assertThrows(IllegalArgumentException.class, () -> props("r", "{text}", QWEN_QUERY, "has {query}", null, 0.999));
        assertThrows(IllegalArgumentException.class, () -> props("r", "{text}", QWEN_QUERY, null, null, 0));
        assertThrows(IllegalArgumentException.class, () -> props("r", "{text}", QWEN_QUERY, null, null, 1.5));
    }

    @Test
    void toStringHidesApiKey() {
        EmbeddingProperties p = new EmbeddingProperties(URI.create("http://h/v1"), "secret", "m", "org/m", "r", 8,
                EmbeddingSpec.Pooling.MEAN, true, 512, 2, Path.of("t.json"), null, null, null, null, 0.999, 32, 3,
                Duration.ofSeconds(2), Duration.ofSeconds(10), Duration.ofSeconds(60));
        assertTrue(p.toString().contains("******"));
        assertTrue(!p.toString().contains("secret"));
    }
}
