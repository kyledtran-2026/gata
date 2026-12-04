package local.kdt.gata.llm;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

/** Chat and vision model settings ({@code gata.llm.chat.*}, {@code gata.llm.vision.*}). */
@Validated
@ConfigurationProperties("gata.llm")
public record LlmProperties(@Valid @NotNull ModelSettings chat, @Valid @NotNull ModelSettings vision) {

    /**
     * @param url           base URL including /v1, for example http://localhost:8789/v1
     * @param topP          not sent when unset, so the server default applies
     * @param seed          not sent when unset; set it for repeatable output where the server supports it
     * @param maxTokens     output limit; a response that reaches it is cut off and rejected
     * @param requestTimeout time for the whole generation; long outputs on a busy GPU take minutes
     * @param maxImageSize  largest image accepted by describeImage (vision only)
     */
    public record ModelSettings(
            @NotNull URI url,
            @NotBlank String model,
            String apiKey,
            @DefaultValue("0.0") double temperature,
            Double topP,
            @Positive @DefaultValue("8192") int maxTokens,
            Integer seed,
            @PositiveOrZero @DefaultValue("2") int maxRetries,
            @NotNull @DefaultValue("5s") Duration retryBackoff,
            @NotNull @DefaultValue("10s") Duration connectTimeout,
            @NotNull @DefaultValue("10m") Duration requestTimeout,
            @NotNull @DefaultValue("20MB") DataSize maxImageSize) {

        public ModelSettings {
            Objects.requireNonNull(url, "url is required");
            if (url.getPath() != null && url.getPath().endsWith("/chat/completions")) {
                throw new IllegalArgumentException("url must be the base URL ending in /v1, not the /chat/completions endpoint: " + url);
            }
            apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey;
        }

        public OpenAiCompatibleClient.Settings clientSettings() {
            return new OpenAiCompatibleClient.Settings(url, apiKey, connectTimeout, requestTimeout, maxRetries, retryBackoff);
        }

        /** Never print the API key. */
        @Override
        public String toString() {
            return "ModelSettings[url=" + url + ", model=" + model + ", apiKey=" + (apiKey == null ? null : "******")
                    + ", temperature=" + temperature + ", maxTokens=" + maxTokens + "]";
        }
    }
}
