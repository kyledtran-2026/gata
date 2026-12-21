package net.peaxy.gata.intake.extraction.spelling;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The spelling dictionary the text repairs test words against ({@code gata.spelling.*}).
 *
 * <p>A prefix of its own rather than {@code gata.text.*}, which {@code TextNormalizationProperties}
 * binds as a whole.
 *
 * @param dictionary Spring resource location of the Hunspell files without extension; {@code .aff}
 *                   and {@code .dic} are added. The default is the en_US dictionary in the jar
 *                   ({@code dictionaries/README.md} names its release); {@code file:/opt/gata/dict/en_US}
 *                   replaces it without a rebuild.
 */
@Validated
@ConfigurationProperties("gata.spelling")
public record SpellingProperties(@NotBlank @DefaultValue("classpath:dictionaries/en_US") String dictionary) {
}
