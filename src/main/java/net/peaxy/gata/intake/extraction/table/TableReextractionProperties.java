package net.peaxy.gata.intake.extraction.table;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Table re-extraction settings ({@code gata.extraction.table.reextraction.*}).
 *
 * @param maxTokens output limit of one page read. A parts-list page of 50 rows and 7 columns is
 *                  about 2,500 tokens of JSON (codes and part numbers take one token per two or
 *                  three characters); the limit leaves room for the densest pages and stops a
 *                  repetition loop within a minute or two instead of at the server's limit.
 */
@Validated
@ConfigurationProperties("gata.extraction.table.reextraction")
public record TableReextractionProperties(
        @Positive @DefaultValue("8192") int maxTokens) {
}