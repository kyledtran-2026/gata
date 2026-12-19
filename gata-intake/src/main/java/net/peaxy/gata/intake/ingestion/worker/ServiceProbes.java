package net.peaxy.gata.intake.ingestion.worker;

import jakarta.annotation.PreDestroy;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.core.llm.OpenAiCompatibleClient;
import net.peaxy.gata.intake.embedding.EmbeddingProperties;
import net.peaxy.gata.intake.ingestion.step.ModelService;
import net.peaxy.gata.intake.llm.LlmService;
import net.peaxy.gata.intake.mineru.MineruProperties;
import net.peaxy.gata.intake.mineru.MineruService;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Asks each service whether it answers, with a cheap request that does no work: {@code GET /models}
 * on the model servers, {@code GET /v1/health} on MinerU. A probe takes no model-server permit, so
 * it answers while long generations hold them.
 *
 * <p>Any answer means up, an error status included: a server that refuses {@code /models} with
 * 404 is running, and a step's real request will tell whether it accepts work. Only no answer
 * (connection refused, timeout, 429 or 5xx) keeps a service paused.
 */
@Component
public class ServiceProbes implements AutoCloseable {

    private final LlmService llm;
    private final MineruService mineru;
    private final MineruProperties mineruProps;
    private final OpenAiCompatibleClient embedding;
    private final Duration timeout;

    public ServiceProbes(LlmService llm, MineruService mineru, MineruProperties mineruProps,
                         EmbeddingProperties embeddingProps, JsonMapper json, WorkerProperties props) {
        this.llm = llm;
        this.mineru = mineru;
        this.mineruProps = mineruProps;
        this.embedding = new OpenAiCompatibleClient(embeddingProps.clientSettings(), json);
        this.timeout = props.services().probeTimeout();
    }

    /** @return empty when the service answers; otherwise why it did not */
    public Optional<String> probe(ModelService service) {
        try {
            switch (service) {
                case CHAT -> llm.listModels(LlmService.Role.CHAT, timeout);
                case VISION -> llm.listModels(LlmService.Role.VISION, timeout);
                case EMBEDDING -> embedding.get("/models", timeout, JsonNode.class);
                case MINERU -> {
                    Map<URI, Boolean> health = mineru.health();
                    if (!health.containsValue(true)) {
                        return Optional.of("No MinerU server answers /v1/health among " + health.keySet());
                    }
                }
            }
            return Optional.empty();
        } catch (LlmException.Unavailable e) {
            return Optional.of(e.getMessage());
        } catch (LlmException.Rejected e) {
            return Optional.empty(); // it answered
        }
    }

    /**
     * The services on the same server as {@code service}, itself included: chat and vision
     * configured with one URL are one server, and one is down when the other is.
     */
    public Set<ModelService> sameServer(ModelService service) {
        URI url = url(service);
        if (url == null) {
            return EnumSet.of(service);
        }
        Set<ModelService> same = EnumSet.of(service);
        Arrays.stream(ModelService.values()).filter(s -> Objects.equals(url(s), url)).forEach(same::add);
        return same;
    }

    /** The servers a service is reached at: the model server's base URL, or MinerU's router or instances. */
    public List<URI> urls(ModelService service) {
        URI url = url(service);
        return url != null ? List.of(url) : mineruProps.baseUrls();
    }

    /** A model server's base URL without a trailing slash; null for MinerU, which can be several servers. */
    @Nullable URI url(ModelService service) {
        URI url = switch (service) {
            case CHAT -> llm.serverUrl(LlmService.Role.CHAT);
            case VISION -> llm.serverUrl(LlmService.Role.VISION);
            case EMBEDDING -> embedding.baseUrl();
            case MINERU -> null;
        };
        if (url == null) {
            return null;
        }
        String s = url.normalize().toString();
        return URI.create(s.endsWith("/") ? s.substring(0, s.length() - 1) : s);
    }

    @Override
    @PreDestroy
    public void close() {
        embedding.close();
    }
}
