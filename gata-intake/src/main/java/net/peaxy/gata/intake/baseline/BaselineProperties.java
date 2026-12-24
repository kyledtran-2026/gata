package net.peaxy.gata.intake.baseline;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the baseline indexes ({@code gata.baseline.*}). The STRUCTURE level has none: it is
 * chunked with the run's extraction profile, as the live index is, so that the two differ by model
 * output alone.
 */
@Validated
@ConfigurationProperties("gata.baseline")
public record BaselineProperties(@Valid @DefaultValue Simple simple) {

    /**
     * How {@link SimpleChunker} cuts text.
     *
     * @param targetTokens  most tokens of a chunk, header included
     * @param overlapTokens most tokens a chunk repeats from the one before it; 60 is 15% of 400
     */
    public record Simple(@Min(SimpleChunker.MIN_TARGET_TOKENS) @DefaultValue("400") int targetTokens,
                         @PositiveOrZero @DefaultValue("60") int overlapTokens) {
    }
}
