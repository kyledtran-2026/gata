package net.peaxy.gata.intake.embedding;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import net.peaxy.gata.core.embedding.EmbeddingSpec;
import net.peaxy.gata.core.embedding.QuerySpec;
import net.peaxy.gata.core.llm.OpenAiCompatibleClient;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;

/**
 * Embedding model settings ({@code gata.llm.embedding.*}) for an OpenAI-compatible server (vLLM,
 * llama.cpp server). They fall in three groups:
 *
 * <ul>
 * <li><b>Identity</b> ({@code model-id}, {@code model-revision}, {@code dimension}, {@code pooling},
 *     {@code normalized}, {@code document-template}, and the tokenizer file's hash): what a stored
 *     vector is. Combined into {@link EmbeddingSpec}; changing any of them makes a new embedding space.</li>
 * <li><b>Query format</b> ({@code query-template}, {@code canary-instruction},
 *     {@code default-query-instruction}): how queries are built. The template is the model's
 *     format; instructions belong to projects, with the default for projects that set none.</li>
 * <li><b>Transport</b> (URL, served name, batch size, timeouts, retries): how vectors are requested.</li>
 * </ul>
 *
 * @param model                    served model name, sent in every request; not part of the identity
 * @param modelId                  canonical model id, for example {@code Qwen/Qwen3-Embedding-0.6B}
 * @param modelRevision            Hugging Face commit of the served weights, or {@code sha256:<hex>}
 *                                 of the weights file; nothing on the server reports it, so it is declared
 * @param dimension                length every returned vector must have
 * @param maxInputTokens           the server's input limit (vLLM {@code max_model_len})
 * @param specialTokens            tokens the model adds to every input (1 for Qwen3's end-of-text token)
 * @param tokenizer                the model's {@code tokenizer.json}, copied from the server
 * @param documentTemplate         wraps stored text; holds {@code {text}} once
 * @param queryTemplate            the model's query format; holds {@code {query}} once and
 *                                 {@code {instruction}} at most once
 * @param canaryInstruction        fixed instruction of the space's query canaries; never changes for a space
 * @param defaultQueryInstruction  instruction for projects without their own
 * @param minCanaryCosine          lowest cosine a canary check accepts
 * @param batchSize                texts per request; servers limit batch size and total tokens per request
 */
@Validated
@ConfigurationProperties("gata.llm.embedding")
public record EmbeddingProperties(
        @NotNull URI url,
        String apiKey,
        @NotBlank String model,
        @NotBlank String modelId,
        String modelRevision,
        @Positive int dimension,
        @NotNull @DefaultValue("LAST_TOKEN") EmbeddingSpec.Pooling pooling,
        @DefaultValue("true") boolean normalized,
        @Positive @DefaultValue("8192") int maxInputTokens,
        @PositiveOrZero @DefaultValue("1") int specialTokens,
        @NotNull Path tokenizer,
        @DefaultValue(EmbeddingSpec.TEXT) String documentTemplate,
        @DefaultValue("{instruction}{query}") String queryTemplate,
        @DefaultValue(EmbeddingProperties.NEUTRAL_INSTRUCTION) String canaryInstruction,
        @DefaultValue(EmbeddingProperties.NEUTRAL_INSTRUCTION) String defaultQueryInstruction,
        @DefaultValue("0.999") double minCanaryCosine,
        @Positive @DefaultValue("32") int batchSize,
        @PositiveOrZero @DefaultValue("3") int maxRetries,
        @NotNull @DefaultValue("2s") Duration retryBackoff,
        @NotNull @DefaultValue("10s") Duration connectTimeout,
        @NotNull @DefaultValue("60s") Duration requestTimeout) {

    /** Fits any collection, so a project without its own instruction is never steered toward one domain. */
    public static final String NEUTRAL_INSTRUCTION = "Given a question, retrieve passages that answer it";

    public EmbeddingProperties {
        Objects.requireNonNull(url, "gata.llm.embedding.url is required");
        String u = url.toString();
        url = u.endsWith("/") ? URI.create(u.substring(0, u.length() - 1)) : url;
        apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey;
        if (modelRevision == null || modelRevision.isBlank()) {
            throw new IllegalArgumentException("gata.llm.embedding.model-revision (LLM_EMBEDDING_MODEL_REVISION) is"
                    + " required: the Hugging Face commit of the weights the server loads, or sha256:<hex> of its"
                    + " model.safetensors. It is part of the embedding space's identity.");
        }
        modelRevision = modelRevision.strip();
        if (dimension <= 0 || dimension > EmbeddingSpec.MAX_DIMENSION) {
            throw new IllegalArgumentException("gata.llm.embedding.dimension must be the model's vector length, 1 to "
                    + EmbeddingSpec.MAX_DIMENSION);
        }
        if (specialTokens >= maxInputTokens) {
            throw new IllegalArgumentException("gata.llm.embedding.special-tokens must be smaller than max-input-tokens");
        }
        documentTemplate = documentTemplate == null ? EmbeddingSpec.TEXT : documentTemplate;
        EmbeddingSpec.checkDocumentTemplate(documentTemplate);
        queryTemplate = queryTemplate == null ? "{instruction}{query}" : queryTemplate;
        canaryInstruction = orNeutral(canaryInstruction);
        defaultQueryInstruction = orNeutral(defaultQueryInstruction);
        // Building both specs runs every template and instruction check at startup.
        new QuerySpec(queryTemplate, canaryInstruction);
        new QuerySpec(queryTemplate, defaultQueryInstruction);
        if (!(minCanaryCosine > 0 && minCanaryCosine <= 1)) {
            throw new IllegalArgumentException("gata.llm.embedding.min-canary-cosine must be in (0, 1]");
        }
        if (batchSize <= 0) {
            throw new IllegalArgumentException("gata.llm.embedding.batch-size must be positive");
        }
    }

    public OpenAiCompatibleClient.Settings clientSettings() {
        return new OpenAiCompatibleClient.Settings(url, apiKey, connectTimeout, requestTimeout, maxRetries, retryBackoff);
    }

    /** The identity of the configured model, given the hash of its tokenizer file. */
    public EmbeddingSpec spec(String tokenizerSha256) {
        return EmbeddingSpec.of(modelId, modelRevision, dimension, pooling, normalized, documentTemplate, tokenizerSha256);
    }

    /** Query format of the space's canaries. */
    public QuerySpec canaryQuerySpec() {
        return new QuerySpec(queryTemplate, canaryInstruction);
    }

    /** Query format for a project's instruction; null or blank means the project has none. */
    public QuerySpec querySpec(String instruction) {
        return new QuerySpec(queryTemplate, instruction == null || instruction.isBlank() ? defaultQueryInstruction : instruction);
    }

    /** Never print the API key. */
    @Override
    public String toString() {
        return "EmbeddingProperties[url=" + url + ", model=" + model + ", modelId=" + modelId
                + ", modelRevision=" + modelRevision + ", apiKey=" + (apiKey == null ? null : "******")
                + ", dimension=" + dimension + ", tokenizer=" + tokenizer + ", batchSize=" + batchSize
                + ", maxRetries=" + maxRetries + "]";
    }

    private static String orNeutral(String instruction) {
        return instruction == null || instruction.isBlank() ? NEUTRAL_INSTRUCTION : instruction.strip();
    }
}
