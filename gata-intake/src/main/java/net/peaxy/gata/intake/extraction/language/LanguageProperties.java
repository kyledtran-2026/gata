package net.peaxy.gata.intake.extraction.language;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * When a text counts as another language than the project's ({@code gata.language.*}). Every limit
 * errs on the side of keeping text; see {@link LanguageDetection}.
 *
 * @param minLetters     texts with fewer letters are never judged: part numbers, names, short labels
 * @param minGap         how far the project's language must score below the best one, on the detector's
 *                       scale where the best is 1.0. Higher keeps more text of other languages; lower
 *                       starts to lose letter-spaced text of the project's language
 * @param partMinLetters a sentence or a side of a slash with at least this many letters that reads as
 *                       the project's language keeps the whole text
 */
@Validated
@ConfigurationProperties("gata.language")
public record LanguageProperties(
        @Positive @DefaultValue("30") int minLetters,
        @DecimalMin("0.01") @DecimalMax("0.99") @DefaultValue("0.10") double minGap,
        @Positive @DefaultValue("15") int partMinLetters) {
}
