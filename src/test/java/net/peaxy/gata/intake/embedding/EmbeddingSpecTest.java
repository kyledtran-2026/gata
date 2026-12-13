package net.peaxy.gata.intake.embedding;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmbeddingSpecTest {

    static final String TOKENIZER_SHA = "0".repeat(63) + "1";

    static EmbeddingSpec qwen() {
        return EmbeddingSpec.of("Qwen/Qwen3-Embedding-0.6B", "test-revision-1", 1024,
                EmbeddingSpec.Pooling.LAST_TOKEN, true, "{text}", TOKENIZER_SHA);
    }

    /**
     * Pins the canonical form and its hash. Stored fingerprints in gata_embedding_spaces and in
     * GATA-CHAT releases depend on both: if this test fails, existing spaces no longer match their
     * configuration. Change the form only with a new SPEC_VERSION.
     */
    @Test
    void canonicalFormAndFingerprintArePinned() {
        assertEquals("""
                specVersion=1
                modelId="Qwen/Qwen3-Embedding-0.6B"
                modelRevision="test-revision-1"
                dimension=1024
                pooling=LAST_TOKEN
                normalized=true
                distance=COSINE
                documentTemplate="{text}"
                tokenizerSha256="0000000000000000000000000000000000000000000000000000000000000001"
                """, qwen().canonical());
        assertEquals(PINNED_FINGERPRINT, qwen().fingerprint());
    }

    static final String PINNED_FINGERPRINT = "08d53ef6c01b2ae2e34b0e45a78f49359e6b493f175c2c3ed1a4e35d35ed3661";

    @Test
    void nameIsReadableAndCarriesTheFingerprint() {
        EmbeddingSpec spec = qwen();
        assertEquals("qwen3-embedding-0.6b-d1024-" + spec.fingerprint().substring(0, 12), spec.name());
    }

    @Test
    void everyIdentityFieldChangesTheFingerprint() {
        String base = qwen().fingerprint();
        assertNotEquals(base, EmbeddingSpec.of("Qwen/Qwen3-Embedding-4B", "test-revision-1", 1024,
                EmbeddingSpec.Pooling.LAST_TOKEN, true, "{text}", TOKENIZER_SHA).fingerprint());
        assertNotEquals(base, EmbeddingSpec.of("Qwen/Qwen3-Embedding-0.6B", "other", 1024,
                EmbeddingSpec.Pooling.LAST_TOKEN, true, "{text}", TOKENIZER_SHA).fingerprint());
        assertNotEquals(base, EmbeddingSpec.of("Qwen/Qwen3-Embedding-0.6B", "test-revision-1", 512,
                EmbeddingSpec.Pooling.LAST_TOKEN, true, "{text}", TOKENIZER_SHA).fingerprint());
        assertNotEquals(base, EmbeddingSpec.of("Qwen/Qwen3-Embedding-0.6B", "test-revision-1", 1024,
                EmbeddingSpec.Pooling.MEAN, true, "{text}", TOKENIZER_SHA).fingerprint());
        assertNotEquals(base, EmbeddingSpec.of("Qwen/Qwen3-Embedding-0.6B", "test-revision-1", 1024,
                EmbeddingSpec.Pooling.LAST_TOKEN, false, "{text}", TOKENIZER_SHA).fingerprint());
        assertNotEquals(base, EmbeddingSpec.of("Qwen/Qwen3-Embedding-0.6B", "test-revision-1", 1024,
                EmbeddingSpec.Pooling.LAST_TOKEN, true, "passage: {text}", TOKENIZER_SHA).fingerprint());
        assertNotEquals(base, EmbeddingSpec.of("Qwen/Qwen3-Embedding-0.6B", "test-revision-1", 1024,
                EmbeddingSpec.Pooling.LAST_TOKEN, true, "{text}", "0".repeat(63) + "2").fingerprint());
    }

    @Test
    void templateWithNewlineStaysOnOneLine() {
        EmbeddingSpec spec = EmbeddingSpec.of("m", "r", 8, EmbeddingSpec.Pooling.MEAN, true,
                "doc:\n{text}\nmodelId=\"x\"", TOKENIZER_SHA);
        assertEquals(9, spec.canonical().lines().count());
        assertTrue(spec.canonical().contains("documentTemplate=\"doc:\\n{text}\\nmodelId=\\\"x\\\"\""));
    }

    @Test
    void documentInputWrapsText() {
        EmbeddingSpec spec = EmbeddingSpec.of("m", "r", 8, EmbeddingSpec.Pooling.MEAN, true, "passage: {text}", TOKENIZER_SHA);
        assertEquals("passage: torque {text} literal", spec.documentInput("torque {text} literal"));
    }

    @Test
    void rejectsInvalidSpecs() {
        assertThrows(IllegalArgumentException.class, () -> EmbeddingSpec.of(" ", "r", 8,
                EmbeddingSpec.Pooling.MEAN, true, "{text}", TOKENIZER_SHA));
        assertThrows(IllegalArgumentException.class, () -> EmbeddingSpec.of("m", "", 8,
                EmbeddingSpec.Pooling.MEAN, true, "{text}", TOKENIZER_SHA));
        assertThrows(IllegalArgumentException.class, () -> EmbeddingSpec.of("m", "r", 16_001,
                EmbeddingSpec.Pooling.MEAN, true, "{text}", TOKENIZER_SHA));
        assertThrows(IllegalArgumentException.class, () -> EmbeddingSpec.of("m", "r", 8,
                EmbeddingSpec.Pooling.MEAN, true, "no placeholder", TOKENIZER_SHA));
        assertThrows(IllegalArgumentException.class, () -> EmbeddingSpec.of("m", "r", 8,
                EmbeddingSpec.Pooling.MEAN, true, "{text}", "ABC"));
        assertThrows(IllegalArgumentException.class, () -> new EmbeddingSpec(2, "m", "r", 8,
                EmbeddingSpec.Pooling.MEAN, true, EmbeddingSpec.Distance.COSINE, "{text}", TOKENIZER_SHA));
    }
}
