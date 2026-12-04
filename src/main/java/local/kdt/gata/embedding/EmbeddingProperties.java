package local.kdt.gata.embedding;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import local.kdt.gata.llm.OpenAiCompatibleClient;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

/**
 * Embedding model settings ({@code gata.llm.embedding.*}) for an OpenAI-compatible server
 * (vLLM, llama-swap, llama.cpp server).
 *
 * @param url            base URL including /v1, for example http://localhost:8789/v1
 * @param apiKey         sent as a Bearer token when set; most local servers need none
 * @param dimension      expected vector length; must match the vector(N) columns. Every response is checked against it
 * @param queryPrefix    prepended to search queries; some models need it (bge-*-v1.5 recommends
 *                       "Represent this sentence for searching relevant passages: ")
 * @param documentPrefix prepended to stored text; some models (e5, nomic) need "passage: " or similar
 * @param batchSize      texts per request; servers limit batch size and total tokens per request
 */
@Validated
@ConfigurationProperties("gata.llm.embedding")
public record EmbeddingProperties(
        @NotNull URI url,
        @NotBlank String model,
        String apiKey,
        @Positive int dimension,
        @DefaultValue("") String queryPrefix,
        @DefaultValue("") String documentPrefix,
        @Positive @DefaultValue("32") int batchSize,
        @PositiveOrZero @DefaultValue("3") int maxRetries,
        @NotNull @DefaultValue("2s") Duration retryBackoff,
        @NotNull @DefaultValue("10s") Duration connectTimeout,
        @NotNull @DefaultValue("60s") Duration requestTimeout) {

    public EmbeddingProperties {
        Objects.requireNonNull(url, "gata.llm.embedding.url is required");
        String u = url.toString();
        url = u.endsWith("/") ? URI.create(u.substring(0, u.length() - 1)) : url;
        apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey;
        queryPrefix = queryPrefix == null ? "" : queryPrefix;
        documentPrefix = documentPrefix == null ? "" : documentPrefix;
        if (dimension <= 0) {
            throw new IllegalArgumentException("gata.llm.embedding.dimension must be set to the model's vector length");
        }
        if (batchSize <= 0) {
            throw new IllegalArgumentException("gata.llm.embedding.batch-size must be positive");
        }
    }

    public OpenAiCompatibleClient.Settings clientSettings() {
        return new OpenAiCompatibleClient.Settings(url, apiKey, connectTimeout, requestTimeout, maxRetries, retryBackoff);
    }

    /** Never print the API key. */
    @Override
    public String toString() {
        return "EmbeddingProperties[url=" + url + ", model=" + model + ", apiKey=" + (apiKey == null ? null : "******")
                + ", dimension=" + dimension + ", batchSize=" + batchSize + ", maxRetries=" + maxRetries + "]";
    }
}
