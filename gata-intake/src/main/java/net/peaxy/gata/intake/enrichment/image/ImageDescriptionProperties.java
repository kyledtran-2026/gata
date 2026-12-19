package net.peaxy.gata.intake.enrichment.image;

import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Image description settings ({@code gata.enrichment.image.*}). How many vision calls run at once is
 * the vision server's setting, {@code gata.llm.vision.max-concurrent-calls}, shared by every caller.
 *
 * @param minWidth        images narrower than this are skipped without a model call
 * @param minHeight       images shorter than this are skipped without a model call
 * @param maxContextChars longest nearby text put in the prompt. Context helps with terms, but a whole
 *                        page of it makes the model describe the text instead of the image.
 * @param maxTokens       output limit of a description call, set above the longest answer the
 *                        schema allows (see {@link ImageDescription}): all-caps names and part
 *                        numbers take one token per two or three characters, so a full answer for
 *                        a dense diagram reaches about 3,500 tokens. A loop is ended earlier by
 *                        the schema's length limits and the retry with another seed.
 */
@Validated
@ConfigurationProperties("gata.enrichment.image")
public record ImageDescriptionProperties(
        @PositiveOrZero @DefaultValue("48") int minWidth,
        @PositiveOrZero @DefaultValue("48") int minHeight,
        @Positive @DefaultValue("2000") int maxContextChars,
        @Positive @DefaultValue("6144") int maxTokens) {
}
