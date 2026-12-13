package net.peaxy.gata.intake.llm;

import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Startup check of the chat and vision model servers ({@code gata.llm.startup-check.*}).
 *
 * @param mode    OFF (no check), WARN (log problems and start anyway), or FAIL (stop startup when a
 *                server cannot be reached or does not list its configured model)
 * @param timeout time for each {@code GET /models}; the check runs before the worker starts, so
 *                this bounds how much a down server delays startup
 */
@Validated
@ConfigurationProperties("gata.llm.startup-check")
public record LlmStartupCheckProperties(
        @NotNull @DefaultValue("WARN") Mode mode,
        @NotNull @DefaultValue("10s") Duration timeout) {

    public enum Mode { OFF, WARN, FAIL }
}
