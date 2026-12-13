package net.peaxy.gata.intake.embedding.token;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TokenCounterTest {

    /**
     * A word-level tokenizer saved by the Python tokenizers library (the Rust core DJL wraps). Its
     * post-processor appends {@code <eos>} like Qwen3's, so counts must leave it out.
     */
    static final Path WORDLEVEL = Path.of("src/test/resources/tokenizers/wordlevel/tokenizer.json");

    /** The real tokenizer, when copied from the server; tests on it are skipped otherwise. */
    static final Path QWEN3 = Path.of("deploy/models/Qwen3-Embedding-0.6B/tokenizer.json");

    @Test
    void estimateIsPessimistic() {
        assertEquals(0, EstimatingTokenCounter.INSTANCE.count(""));
        assertEquals(1, EstimatingTokenCounter.INSTANCE.count("ab"));
        assertEquals(4, EstimatingTokenCounter.INSTANCE.count("MS51957-28"));
    }

    @Test
    void countsWithoutSpecialTokens() {
        try (HuggingFaceTokenCounter counter = HuggingFaceTokenCounter.load(WORDLEVEL)) {
            // [UNK] the [UNK] hinge bolts to 45 [UNK] [UNK] [UNK] . : 11 tokens; with <eos> it would be 12
            assertEquals(11, counter.count("Torque the PME hinge bolts to 45 in-lb."));
            assertEquals(0, counter.count(""));
            assertEquals(64, counter.sha256().length());
        }
    }

    @Test
    void neverTruncates() {
        try (HuggingFaceTokenCounter counter = HuggingFaceTokenCounter.load(WORDLEVEL)) {
            assertEquals(20_000, counter.count("bolts ".repeat(20_000)));
        }
    }

    @Test
    void safeAcrossThreads() throws Exception {
        try (HuggingFaceTokenCounter counter = HuggingFaceTokenCounter.load(WORDLEVEL);
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = IntStream.range(0, 200)
                    .mapToObj(i -> executor.submit(() -> counter.count("hinge bolts ".repeat(i + 1))))
                    .toList();
            for (int i = 0; i < results.size(); i++) {
                assertEquals(2 * (i + 1), (int) results.get(i).get());
            }
        }
    }

    @Test
    void missingFileSaysWhatToDo() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> HuggingFaceTokenCounter.load(Path.of("no/such/tokenizer.json")));
        assertTrue(e.getMessage().contains("LLM_EMBEDDING_TOKENIZER"));
    }

    /**
     * On the real Qwen3 tokenizer: long text is counted in full, so 8,000 copies count 800 times
     * as many tokens as 10 copies (within 1% for merges at the joins). A tokenizer that truncates
     * at any length up to 131,072 tokens fails this. Also prints how the estimate compares, since
     * the estimate is meant to run high on technical text.
     */
    @Test
    void qwen3CountsLongTechnicalTextInFull() {
        assumeTrue(Files.isRegularFile(QWEN3), "copy tokenizer.json from the embedding server to " + QWEN3);
        String unit = "WARNING: Torque the PME hinge bolts (MS51957-28) to 45 in-lb. See 6-4.3 and Table 7-8. ";
        try (HuggingFaceTokenCounter counter = HuggingFaceTokenCounter.load(QWEN3)) {
            int ten = counter.count(unit.repeat(10));
            int long_ = counter.count(unit.repeat(8_000));
            assertTrue(long_ > 131_072, "counted " + long_ + "; the tokenizer truncates");
            assertEquals(800.0, (double) long_ / ten, 8.0);
            System.out.printf("Qwen3: %d tokens for %d chars (%.2f chars/token); estimate %d%n", ten,
                    unit.length() * 10, unit.length() * 10.0 / ten, EstimatingTokenCounter.INSTANCE.count(unit.repeat(10)));
        }
    }
}
