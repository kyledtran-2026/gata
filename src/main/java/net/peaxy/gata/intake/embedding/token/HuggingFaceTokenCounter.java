package net.peaxy.gata.intake.embedding.token;

import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import net.peaxy.gata.intake.common.util.Hashes;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Exact token counts from the model's own {@code tokenizer.json}, through DJL's binding of the
 * Hugging Face {@code tokenizers} library. Offline and independent of the embedding server, so
 * chunking (step 30) runs while the server is down, on an air-gapped host, or on a tablet.
 *
 * <p>The file must be the one the server loads (copy it from the server's model directory): its
 * SHA-256 is part of the embedding space's fingerprint.
 *
 * <p>Truncation and padding are switched off explicitly. With truncation on, a text over the
 * tokenizer's maximum length would count as the maximum, and the chunker would believe an
 * oversized chunk fits.
 */
public final class HuggingFaceTokenCounter implements TokenCounter, AutoCloseable {

    private final HuggingFaceTokenizer tokenizer;
    private final Path file;
    private final String sha256;

    private HuggingFaceTokenCounter(HuggingFaceTokenizer tokenizer, Path file, String sha256) {
        this.tokenizer = tokenizer;
        this.file = file;
        this.sha256 = sha256;
    }

    /**
     * @param file the model's {@code tokenizer.json}
     * @throws IllegalStateException when the file is missing or cannot be loaded, with what to do
     */
    public static HuggingFaceTokenCounter load(Path file) {
        Path absolute = file.toAbsolutePath().normalize();
        if (!Files.isRegularFile(absolute)) {
            throw new IllegalStateException("Tokenizer file " + absolute + " does not exist. Copy tokenizer.json from"
                    + " the embedding server's model directory (the one vLLM loads) to this path, or set"
                    + " LLM_EMBEDDING_TOKENIZER to where it is.");
        }
        String sha256;
        try {
            sha256 = Hashes.sha256Hex(absolute);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read tokenizer file " + absolute, e);
        }
        try {
            HuggingFaceTokenizer tokenizer = HuggingFaceTokenizer.builder()
                    .optTokenizerPath(absolute)
                    .optAddSpecialTokens(false)
                    .optTruncation(false)
                    .optPadding(false)
                    .build();
            return new HuggingFaceTokenCounter(tokenizer, absolute, sha256);
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Cannot load tokenizer " + absolute + ": " + e.getMessage(), e);
        }
    }

    @Override
    public int count(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        // Special tokens off here as well: the builder option sets the default for encode(String),
        // this states it for the call that counts.
        Encoding encoding = tokenizer.encode(text, false, false);
        return encoding.getIds().length;
    }

    public Path file() {
        return file;
    }

    /** SHA-256 of the tokenizer file, an input of the embedding space's fingerprint. */
    public String sha256() {
        return sha256;
    }

    @Override
    public void close() {
        tokenizer.close();
    }
}
