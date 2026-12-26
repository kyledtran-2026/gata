package net.peaxy.gata.intake.rerank;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import net.peaxy.gata.core.llm.OpenAiCompatibleClient;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.time.Duration;

/**
 * The reranker server ({@code gata.llm.rerank.*}).
 *
 * @param enabled           off: searches keep the fused order, and nothing is called
 * @param url               base URL including /v1; required when enabled
 * @param model             the name the server gives the model
 * @param candidates        fused candidates a search reranks, the best first
 * @param connectTimeout    time to reach the server
 * @param requestTimeout    time a search waits before it answers in the fused order
 * @param evaluationTimeout time an evaluation waits; longer, because it stops when a call fails
 * @param retryInterval     how long searches leave a server alone that did not answer
 */
@Validated
@ConfigurationProperties("gata.llm.rerank")
public record RerankProperties(
        @DefaultValue("false") boolean enabled,
        @Nullable URI url,
        @DefaultValue("Qwen/Qwen3-Reranker-0.6B") String model,
        @Nullable String apiKey,
        @Positive @Max(200) @DefaultValue("50") int candidates,
        @NotNull @DefaultValue("1s") Duration connectTimeout,
        @NotNull @DefaultValue("2s") Duration requestTimeout,
        @NotNull @DefaultValue("30s") Duration evaluationTimeout,
        @NotNull @DefaultValue("30s") Duration retryInterval) {

    public RerankProperties {
        url = url == null || url.toString().isBlank() ? null : url;
        apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey;
        if (enabled && url == null) {
            throw new IllegalArgumentException("gata.llm.rerank.url (RERANK_URL) is required when reranking is enabled");
        }
        if (enabled && model.isBlank()) {
            throw new IllegalArgumentException("gata.llm.rerank.model (RERANK_MODEL) is required when reranking is enabled");
        }
        if (url != null && url.getPath() != null && url.getPath().endsWith("/rerank")) {
            throw new IllegalArgumentException("gata.llm.rerank.url must be the base URL ending in /v1, not the /rerank endpoint: " + url);
        }
    }

    /** One try: a search that fails answers in the fused order, which beats answering later. */
    OpenAiCompatibleClient.Settings searchClient() {
        return new OpenAiCompatibleClient.Settings(url, apiKey, connectTimeout, requestTimeout, 0, Duration.ZERO);
    }

    OpenAiCompatibleClient.Settings evaluationClient() {
        return new OpenAiCompatibleClient.Settings(url, apiKey, connectTimeout, evaluationTimeout, 2, Duration.ofSeconds(2));
    }

    /** Never print the API key. */
    @Override
    public String toString() {
        return "RerankProperties[enabled=" + enabled + ", url=" + url + ", model=" + model + ", apiKey="
                + (apiKey == null ? null : "******") + ", candidates=" + candidates + ", requestTimeout=" + requestTimeout + "]";
    }
}
