package net.peaxy.gata.intake.common.util;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Character normalization of extracted text ({@code gata.text.*}); see {@link TextNormalization}
 * for what each does. All on by default.
 */
@ConfigurationProperties("gata.text")
public record TextNormalizationProperties(
        @DefaultValue("true") boolean normalizeHyphens,
        @DefaultValue("true") boolean normalizeSpaces,
        @DefaultValue("true") boolean nfc) {

    public TextNormalization toNormalization() {
        return new TextNormalization(normalizeHyphens, normalizeSpaces, nfc);
    }
}
