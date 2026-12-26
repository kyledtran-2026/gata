package net.peaxy.gata.intake.facets;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of step 650 ({@code gata.facets.*}).
 *
 * @param enabled       off: the step finishes without a call, and stored facets stay as they are
 * @param maxTokens     output limit of one call, reasoning included
 * @param maxInputChars longest text sent about a document
 * @param openingPages  pages from the start of the document whose text is sent
 */
@Validated
@ConfigurationProperties("gata.facets")
public record FacetProperties(
        @DefaultValue("true") boolean enabled,
        @Positive @DefaultValue("4096") int maxTokens,
        @Min(1000) @DefaultValue("8000") int maxInputChars,
        @Positive @DefaultValue("5") int openingPages) {

    /** Registers the properties; a nested class, so the record and its registration stay together. */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(FacetProperties.class)
    static class Registration {
    }
}
