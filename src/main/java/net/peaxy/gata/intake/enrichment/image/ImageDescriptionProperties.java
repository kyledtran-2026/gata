package net.peaxy.gata.intake.enrichment.image;

import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Image description settings ({@code gata.enrichment.image.*}).
 *
 * @param minWidth           images narrower than this are skipped without a model call
 * @param minHeight          images shorter than this are skipped without a model call
 * @param maxContextChars    longest nearby text put in the prompt. Context helps with terms, but a whole
 *                           page of it makes the model describe the text instead of the image.
 * @param maxConcurrentCalls vision calls this instance makes at once, across all runs. Set it to what
 *                           the vision server handles in parallel (llama.cpp --parallel, vLLM batch);
 *                           more only makes requests wait on the server instead of here.
 * @param maxTokens          output limit of a description call, set above the longest answer the
 *                           schema allows (see {@link ImageDescription}): all-caps names and part
 *                           numbers take one token per two or three characters, so a full answer for
 *                           a dense diagram reaches about 3,500 tokens. A loop is ended earlier by
 *                           the schema's length limits and the retry with another seed.
 */
@Validated
@ConfigurationProperties("gata.enrichment.image")
public record ImageDescriptionProperties(
        @PositiveOrZero @DefaultValue("48") int minWidth,
        @PositiveOrZero @DefaultValue("48") int minHeight,
        @Positive @DefaultValue("2000") int maxContextChars,
        @Positive @DefaultValue("1") int maxConcurrentCalls,
        @Positive @DefaultValue("6144") int maxTokens) {
}
