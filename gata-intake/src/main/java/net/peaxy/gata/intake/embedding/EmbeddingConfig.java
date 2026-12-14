package net.peaxy.gata.intake.embedding;

import net.peaxy.gata.core.embedding.EmbeddingClient;
import net.peaxy.gata.core.embedding.EmbeddingSpec;
import net.peaxy.gata.intake.embedding.token.HuggingFaceTokenCounter;
import net.peaxy.gata.intake.embedding.token.TokenCounter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * The configured embedding model's tokenizer and identity. Both are built at startup, so a missing
 * tokenizer file or an undeclared model revision stops the application with a message instead of
 * failing the first chunking run.
 */
@Configuration
@EnableConfigurationProperties(EmbeddingProperties.class)
public class EmbeddingConfig {

    private static final Logger LOG = LoggerFactory.getLogger(EmbeddingConfig.class);

    /**
     * Declared as the concrete type so {@link #embeddingSpec} can read the file's hash; callers
     * inject {@link TokenCounter}. Spring closes it on shutdown (AutoCloseable), which frees the
     * native tokenizer.
     */
    @Bean
    HuggingFaceTokenCounter embeddingTokenCounter(EmbeddingProperties props) {
        return HuggingFaceTokenCounter.load(props.tokenizer());
    }

    @Bean
    EmbeddingSpec embeddingSpec(EmbeddingProperties props, HuggingFaceTokenCounter tokenizer) {
        EmbeddingSpec spec = props.spec(tokenizer.sha256());
        LOG.info("Embedding model {} as {}: revision {}, {} dimensions, tokenizer {} (sha256 {}), fingerprint {}, canary query {}",
                spec.modelId(), spec.name(), spec.modelRevision(), spec.dimension(), tokenizer.file(),
                tokenizer.sha256().substring(0, EmbeddingSpec.SHORT_LENGTH), spec.fingerprint(),
                props.canaryQuerySpec().sha256().substring(0, EmbeddingSpec.SHORT_LENGTH));
        return spec;
    }

    /**
     * The core client for the configured model's space. Spring calls close() on shutdown, because
     * EmbeddingClient is AutoCloseable.
     */
    @Bean
    EmbeddingClient embeddingClient(EmbeddingProperties props, EmbeddingSpec spec, JsonMapper json) {
        return new EmbeddingClient(
                new EmbeddingClient.Settings(props.clientSettings(), props.model(), props.batchSize()), spec, json);
    }
}
