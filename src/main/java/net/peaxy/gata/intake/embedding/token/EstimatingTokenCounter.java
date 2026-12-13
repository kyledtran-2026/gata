package net.peaxy.gata.intake.embedding.token;

/**
 * Estimates tokens from length, for unit tests of the chunker and anything else that must not
 * load a native tokenizer. Never used to build an embedding space: a space's fingerprint includes
 * its real tokenizer.
 *
 * <p>One token per 2.5 characters is deliberately pessimistic. English prose runs near 4
 * characters a token, but technical text full of part numbers and codes ("MS51957-28", "6-4.3")
 * splits into many short tokens, and an estimate that runs high only makes chunks smaller.
 */
public final class EstimatingTokenCounter implements TokenCounter {

    public static final EstimatingTokenCounter INSTANCE = new EstimatingTokenCounter();

    static final double CHARS_PER_TOKEN = 2.5;

    private EstimatingTokenCounter() {
    }

    @Override
    public int count(String text) {
        return text == null || text.isEmpty() ? 0 : (int) Math.ceil(text.length() / CHARS_PER_TOKEN);
    }
}
