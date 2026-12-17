package net.peaxy.gata.chat.onprem.load;

import net.peaxy.gata.chat.core.files.FileStore;
import net.peaxy.gata.chat.core.load.LoadPipeline;
import net.peaxy.gata.chat.core.store.ReleaseStore;
import net.peaxy.gata.chat.onprem.setup.ModelProperties;
import net.peaxy.gata.core.embedding.EmbeddingClient;
import net.peaxy.gata.core.llm.OpenAiCompatibleClient;
import net.peaxy.gata.core.release.ManifestVerifier;
import net.peaxy.gata.core.release.ReleaseValidator;
import net.peaxy.gata.core.release.SigningKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.time.Duration;
import java.util.Map;

/** Puts gata-chat-core's load pipeline together from this install's settings. */
@Configuration
@EnableConfigurationProperties({LoadingProperties.class, ModelProperties.class})
public class LoadingConfig {

    private static final Logger LOG = LoggerFactory.getLogger(LoadingConfig.class);

    /** An evaluation set has some hundred short questions, so the batch size only has to fit every server. */
    private static final int EMBEDDING_BATCH = 32;

    @Bean
    LoadPipeline loadPipeline(LoadingProperties props, ModelProperties models, ReleaseStore store, FileStore files,
                              JsonMapper json) throws IOException {
        ModelProperties.Endpoint server = models.embedding();
        var embedding = new EmbeddingClient.Settings(
                new OpenAiCompatibleClient.Settings(server.url(), server.apiKey(), Duration.ofSeconds(5),
                        Duration.ofSeconds(60), 3, Duration.ofSeconds(1)),
                server.model(), EMBEDDING_BATCH);
        return new LoadPipeline(verifier(props), store, files, spec -> new EmbeddingClient(embedding, spec, json),
                new LoadPipeline.Settings(new ReleaseValidator.Settings(props.channels()), props.evaluationMargin(),
                        props.keepPrevious()));
    }

    private static ManifestVerifier verifier(LoadingProperties props) throws IOException {
        Map<String, PublicKey> trusted = SigningKeys.loadTrusted(props.trustedKeys());
        if (!props.requireSignature()) {
            LOG.warn("Unsigned releases are accepted (gata.chat.loading.require-signature=false). Development only.");
        } else if (trusted.isEmpty()) {
            // The install still answers questions on what it has loaded, so this does not stop startup.
            LOG.warn("No signing key is trusted, so every release is refused. "
                    + "Name the public key files in GATA_CHAT_TRUSTED_KEYS.");
            trusted = keyNobodyHas();
        }
        return new ManifestVerifier(trusted, props.requireSignature());
    }

    /** ManifestVerifier does not take an empty list. The private half of this key is thrown away here. */
    private static Map<String, PublicKey> keyNobodyHas() {
        try {
            PublicKey key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic();
            return Map.of(SigningKeys.keyId(key), key);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
