package net.peaxy.gata.intake.llm;

import org.jspecify.annotations.Nullable;

/**
 * Per-call overrides of a model's configured settings ({@code gata.llm.chat.*}, {@code gata.llm.vision.*}).
 * Null fields keep the configured value.
 *
 * <p>Describers use it to set a max-tokens that fits their own output, far below the server-wide
 * value: a description that has not finished within it is a model caught in a loop, and stopping
 * it there costs a few seconds instead of minutes of generation. The retry after a cut-off sets a
 * new seed and a temperature floor, so the second attempt does not follow the same path into the
 * same loop.
 *
 * @param maxTokens        output limit for this call
 * @param seed             seed for this call
 * @param minTemperature   the configured temperature is raised to this when it is lower
 */
public record LlmCallOptions(@Nullable Integer maxTokens, @Nullable Integer seed, @Nullable Double minTemperature) {

    public static final LlmCallOptions DEFAULT = new LlmCallOptions(null, null, null);

    public static LlmCallOptions maxTokens(int maxTokens) {
        return new LlmCallOptions(maxTokens, null, null);
    }

    /** These options for a second attempt: a different seed, and at least {@code minTemperature}. */
    public LlmCallOptions retry(int newSeed, double minTemperature) {
        return new LlmCallOptions(maxTokens, newSeed, minTemperature);
    }
}
