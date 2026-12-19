package net.peaxy.gata.intake.llm;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import net.peaxy.gata.core.llm.OpenAiCompatibleClient;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Chat and vision model settings ({@code gata.llm.chat.*}, {@code gata.llm.vision.*}). */
@Validated
@ConfigurationProperties("gata.llm")
public record LlmProperties(@Valid @NotNull ModelSettings chat, @Valid @NotNull ModelSettings vision) {

    /**
     * @param url                base URL including /v1, for example http://localhost:8789/v1
     * @param topP               not sent when unset, so the server default applies
     * @param topK               not sent when unset; vLLM and llama.cpp accept it, OpenAI does not
     * @param minP               not sent when unset; vLLM and llama.cpp accept it, OpenAI does not
     * @param seed               not sent when unset; set it for repeatable output where the server supports it
     * @param maxTokens          output limit for calls that do not set their own; a response that
     *                           reaches it is cut off and rejected
     * @param extraParams        more request fields, sent as they are, for options of one server type,
     *                           for example llama.cpp's DRY sampler ({@code dry_multiplier}). Kept here
     *                           rather than as named settings so a server that rejects unknown fields
     *                           only gets them where they are configured. Scalars only: YAML values
     *                           arrive as text and are sent as numbers or booleans when they read as one.
     * @param requestTimeout     time for the whole generation; long outputs on a busy GPU take minutes
     * @param maxImageSize       largest image accepted by describeImage (vision only)
     * @param maxConcurrentCalls requests this instance sends the server at once, from every caller
     *                           ({@link ModelServerLimiter}). Set it to what the server serves in
     *                           parallel (vLLM's batch, llama.cpp --parallel); more only makes requests
     *                           wait on the server instead of here. Chat and vision with the same URL
     *                           are one server and must have the same value.
     */
    public record ModelSettings(
            @NotNull URI url,
            @NotBlank String model,
            String apiKey,
            @DefaultValue("0.0") double temperature,
            Double topP,
            Integer topK,
            Double minP,
            @Positive @DefaultValue("8192") int maxTokens,
            Integer seed,
            Map<String, Object> extraParams,
            @PositiveOrZero @DefaultValue("2") int maxRetries,
            @NotNull @DefaultValue("5s") Duration retryBackoff,
            @NotNull @DefaultValue("10s") Duration connectTimeout,
            @NotNull @DefaultValue("10m") Duration requestTimeout,
            @NotNull @DefaultValue("20MB") DataSize maxImageSize,
            @Positive @DefaultValue("1") int maxConcurrentCalls) {

        private static final Pattern INTEGER = Pattern.compile("-?\\d+");
        private static final Pattern DECIMAL = Pattern.compile("-?\\d*\\.\\d+([eE]-?\\d+)?");

        /** The constructor configuration binds to; the record has a second one for settings built in code. */
        @ConstructorBinding
        public ModelSettings {
            Objects.requireNonNull(url, "url is required");
            if (url.getPath() != null && url.getPath().endsWith("/chat/completions")) {
                throw new IllegalArgumentException("url must be the base URL ending in /v1, not the /chat/completions endpoint: " + url);
            }
            apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey;
            extraParams = typed(extraParams);
        }

        /** Settings built in code (tests) with one call at a time, the configured default. */
        public ModelSettings(URI url, String model, String apiKey, double temperature, Double topP, Integer topK,
                             Double minP, int maxTokens, Integer seed, Map<String, Object> extraParams, int maxRetries,
                             Duration retryBackoff, Duration connectTimeout, Duration requestTimeout,
                             DataSize maxImageSize) {
            this(url, model, apiKey, temperature, topP, topK, minP, maxTokens, seed, extraParams, maxRetries,
                    retryBackoff, connectTimeout, requestTimeout, maxImageSize, 1);
        }

        public OpenAiCompatibleClient.Settings clientSettings() {
            return new OpenAiCompatibleClient.Settings(url, apiKey, connectTimeout, requestTimeout, maxRetries, retryBackoff);
        }

        /**
         * Extra fields with text turned into numbers and booleans, because llama.cpp ignores a
         * field whose JSON type is not the one it expects ("0.8" for dry_multiplier).
         */
        static Map<String, Object> typed(Map<String, Object> raw) {
            Map<String, Object> out = new LinkedHashMap<>();
            if (raw != null) {
                raw.forEach((k, v) -> out.put(k, switch (v) {
                    case String s when INTEGER.matcher(s.strip()).matches() -> Long.parseLong(s.strip());
                    case String s when DECIMAL.matcher(s.strip()).matches() -> Double.parseDouble(s.strip());
                    case String s when s.strip().equalsIgnoreCase("true") || s.strip().equalsIgnoreCase("false") ->
                            Boolean.parseBoolean(s.strip());
                    case null, default -> v;
                }));
            }
            return java.util.Collections.unmodifiableMap(out);
        }

        /** Never print the API key. */
        @Override
        public String toString() {
            return "ModelSettings[url=" + url + ", model=" + model + ", apiKey=" + (apiKey == null ? null : "******")
                    + ", temperature=" + temperature + ", topP=" + topP + ", topK=" + topK + ", minP=" + minP
                    + ", maxTokens=" + maxTokens + ", maxConcurrentCalls=" + maxConcurrentCalls
                    + ", extraParams=" + extraParams + "]";
        }
    }
}
