package net.peaxy.gata.intake.chunking;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import net.peaxy.gata.intake.extraction.structure.GarbleReport;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Settings of the garbled-text report of step 400 ({@code gata.garble-report.*}).
 *
 * @param enabled        whether step 400 writes the report
 * @param minShare       a text is garbled when at least this share of its counted words fails the word test
 * @param minWords       ... and it has at least this many counted words
 * @param maxWords       distinct failing words per document given suggestions, the most frequent first
 * @param maxSuggestions suggestions kept per word
 * @param timeLimit      time Hunspell may spend on one word's suggestions; a partial list after it
 */
@Validated
@ConfigurationProperties("gata.garble-report")
public record GarbleProperties(
        @DefaultValue("true") boolean enabled,
        @DecimalMin(value = "0", inclusive = false) @DecimalMax("1") @DefaultValue("0.2") double minShare,
        @Positive @DefaultValue("5") int minWords,
        @PositiveOrZero @DefaultValue("200") int maxWords,
        @Positive @DefaultValue("5") int maxSuggestions,
        @DefaultValue("100ms") Duration timeLimit) {

    public GarbleReport.Settings settings() {
        return new GarbleReport.Settings(minShare, minWords, maxWords, maxSuggestions);
    }
}
