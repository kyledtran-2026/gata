package local.kdt.gata.embedding;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.annotation.PreDestroy;
import local.kdt.gata.llm.LlmException;
import local.kdt.gata.llm.OpenAiCompatibleClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Creates embeddings with any OpenAI-compatible /embeddings endpoint. HTTP, retries, and error
 * classification come from {@link OpenAiCompatibleClient}; failures are {@link LlmException}.
 *
 * <p>Vectors are {@code float[]}, which pgvector's Java type ({@code PGvector}) accepts directly.
 * Use cosine distance ({@code <=>}, {@code vector_cosine_ops}) so server-side normalization does not matter.
 */
@Service
@EnableConfigurationProperties(EmbeddingProperties.class)
public class EmbeddingService implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(EmbeddingService.class);

    record EmbeddingRequest(String model, List<String> input,
                            @JsonProperty("encoding_format") String encodingFormat) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record EmbeddingResponse(List<Item> data) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Item(int index, float[] embedding) {
    }

    private final EmbeddingProperties props;
    private final OpenAiCompatibleClient client;

    public EmbeddingService(EmbeddingProperties props, JsonMapper json) {
        this.props = props;
        this.client = new OpenAiCompatibleClient(props.clientSettings(), json);
    }

    /** Vector length of the configured model. */
    public int dimension() {
        return props.dimension();
    }

    /** Name of the configured model, to store alongside each vector. */
    public String model() {
        return props.model();
    }

    /**
     * Embeds text to be stored (chunks, summaries, hypothetical questions), in input order.
     * Text must not be blank: an embedding of nothing matches everything poorly and pollutes search.
     */
    public List<float[]> embedDocuments(List<String> texts) {
        return embed(texts, props.documentPrefix());
    }

    /** Embeds a search query. Uses the query prefix, which some models need for good retrieval. */
    public float[] embedQuery(String query) {
        return embed(List.of(query), props.queryPrefix()).getFirst();
    }

    @Override
    @PreDestroy
    public void close() {
        client.close();
    }

    private List<float[]> embed(List<String> texts, String prefix) {
        if (texts.isEmpty()) {
            return List.of();
        }
        for (int i = 0; i < texts.size(); i++) {
            if (texts.get(i) == null || texts.get(i).isBlank()) {
                throw new IllegalArgumentException("Text " + i + " is blank; filter empty text before embedding");
            }
        }
        long start = System.nanoTime();
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (int from = 0; from < texts.size(); from += props.batchSize()) {
            List<String> batch = texts.subList(from, Math.min(from + props.batchSize(), texts.size()))
                    .stream().map(t -> prefix + t).toList();
            EmbeddingResponse response = client.post("/embeddings",
                    new EmbeddingRequest(props.model(), batch, "float"), EmbeddingResponse.class);
            vectors.addAll(check(response, batch.size()));
        }
        LOG.debug("Embedded {} texts with {} in {} ms", texts.size(), props.model(), (System.nanoTime() - start) / 1_000_000);
        return vectors;
    }

    /** Checks count, order, and length, so a misconfigured model fails here instead of at insert time. */
    private List<float[]> check(EmbeddingResponse response, int expected) {
        List<Item> items = response.data() == null ? List.of() : new ArrayList<>(response.data());
        if (items.size() != expected) {
            throw new LlmException.Rejected("Expected " + expected + " embeddings but got " + items.size());
        }
        items.sort(Comparator.comparingInt(Item::index));
        List<float[]> vectors = new ArrayList<>(expected);
        for (int i = 0; i < expected; i++) {
            Item item = items.get(i);
            if (item.index() != i) {
                throw new LlmException.Rejected("Embedding indexes are not 0.." + (expected - 1));
            }
            if (item.embedding() == null || item.embedding().length != props.dimension()) {
                throw new LlmException.Rejected("Model " + props.model() + " returned "
                        + (item.embedding() == null ? 0 : item.embedding().length)
                        + " dimensions but gata.llm.embedding.dimension is " + props.dimension());
            }
            vectors.add(item.embedding());
        }
        return vectors;
    }
}
