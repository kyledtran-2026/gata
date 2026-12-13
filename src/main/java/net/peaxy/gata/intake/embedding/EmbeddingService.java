package net.peaxy.gata.intake.embedding;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.annotation.PreDestroy;
import net.peaxy.gata.intake.llm.LlmException;
import net.peaxy.gata.intake.llm.OpenAiCompatibleClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * Creates embeddings with any OpenAI-compatible /embeddings endpoint. HTTP, retries, and error
 * classification come from {@link OpenAiCompatibleClient}; failures are {@link LlmException}.
 *
 * <p>A thin client: texts in, vectors out. Embedding spaces, canaries, and reuse of stored vectors
 * are built on top of it, so every caller (step 70, canary checks, search) sends exactly the same
 * requests.
 *
 * <p>Every vector is checked (count, order, length, finite values) and, when the spec says vectors
 * are normalized, normalized again here. vLLM normalizes pooled embeddings, but a server that
 * stopped doing so must not change what GATA stores.
 */
@Service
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

    /** Served name of the configured model, as sent in requests. */
    public String model() {
        return props.model();
    }

    /** Query format for a project's instruction; null or blank uses the default instruction. */
    public QuerySpec querySpec(String instruction) {
        return props.querySpec(instruction);
    }

    /**
     * Embeds text to be stored (chunks, summaries, hypothetical questions), in input order, through
     * the document template. Text must not be blank: an embedding of nothing matches everything
     * poorly and pollutes search.
     */
    public List<float[]> embedDocuments(List<String> texts) {
        String template = props.documentTemplate();
        return embed(texts, t -> template.replace(EmbeddingSpec.TEXT, t));
    }

    /** Embeds search queries through the given query format, in input order. */
    public List<float[]> embedQueries(QuerySpec spec, List<String> queries) {
        return embed(queries, spec::apply);
    }

    public float[] embedQuery(QuerySpec spec, String query) {
        return embedQueries(spec, List.of(query)).getFirst();
    }

    /**
     * Embeds model inputs that already went through a template, in input order. For callers that
     * must use a stored space's templates rather than the configured ones: canary checks.
     */
    public List<float[]> embedInputs(List<String> inputs) {
        return embed(inputs, UnaryOperator.identity());
    }

    @Override
    @PreDestroy
    public void close() {
        client.close();
    }

    private List<float[]> embed(List<String> texts, UnaryOperator<String> input) {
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
                    .stream().map(input).toList();
            EmbeddingResponse response = client.post("/embeddings",
                    new EmbeddingRequest(props.model(), batch, "float"), EmbeddingResponse.class);
            vectors.addAll(check(response, batch.size()));
        }
        LOG.debug("Embedded {} texts with {} in {} ms", texts.size(), props.model(), (System.nanoTime() - start) / 1_000_000);
        return vectors;
    }

    /** Checks count, order, length, and values, so a misconfigured model fails here instead of at insert time. */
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
            vectors.add(props.normalized() ? normalize(item.embedding()) : checkFinite(item.embedding()));
        }
        return vectors;
    }

    /**
     * Scales to unit length in place. Rejects NaN, infinities, and the zero vector, none of which
     * has a direction to compare: in pgvector they would sort arbitrarily or fail the query.
     */
    static float[] normalize(float[] v) {
        double sum = 0;
        for (float x : checkFinite(v)) {
            sum += (double) x * x;
        }
        if (sum == 0) {
            throw new LlmException.Rejected("The model returned a zero vector");
        }
        double scale = 1 / Math.sqrt(sum);
        for (int i = 0; i < v.length; i++) {
            v[i] = (float) (v[i] * scale);
        }
        return v;
    }

    static float[] checkFinite(float[] v) {
        for (float x : v) {
            if (!Float.isFinite(x)) {
                throw new LlmException.Rejected("The model returned a vector with a non-finite value (" + x + ")");
            }
        }
        return v;
    }
}
