package net.peaxy.gata.core.embedding;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.core.llm.OpenAiCompatibleClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * Creates embeddings with any OpenAI-compatible /embeddings endpoint for one embedding space. HTTP,
 * retries, and error classification come from {@link OpenAiCompatibleClient}; failures are
 * {@link LlmException}.
 *
 * <p>Built from the space's {@link EmbeddingSpec}, not from loose settings: the document template,
 * the dimension, and whether vectors are normalized are exactly the ones the fingerprint covers.
 * GATA-IN builds it from the configured model's spec, GATA-CHAT from the spec a release carries, so
 * a query vector and the stored document vectors are made the same way on both sides.
 *
 * <p>Every vector is checked (count, order, length, finite values) and, when the spec says vectors
 * are normalized, normalized again here. vLLM normalizes pooled embeddings, but a server that
 * stopped doing so must not change what is stored or searched.
 */
public final class EmbeddingClient implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(EmbeddingClient.class);

    /**
     * How vectors are requested; nothing here changes what a vector is.
     *
     * @param client    server URL, key, timeouts, retries
     * @param model     served model name, sent in every request
     * @param batchSize texts per request; servers limit batch size and total tokens per request
     */
    public record Settings(OpenAiCompatibleClient.Settings client, String model, int batchSize) {
        public Settings {
            Objects.requireNonNull(client, "client");
            if (model == null || model.isBlank()) {
                throw new IllegalArgumentException("model must not be blank");
            }
            if (batchSize <= 0) {
                throw new IllegalArgumentException("batchSize must be positive, not " + batchSize);
            }
        }
    }

    record EmbeddingRequest(String model, List<String> input,
                            @JsonProperty("encoding_format") String encodingFormat) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record EmbeddingResponse(List<Item> data) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Item(int index, float[] embedding) {
    }

    private final Settings settings;
    private final EmbeddingSpec spec;
    private final OpenAiCompatibleClient client;

    public EmbeddingClient(Settings settings, EmbeddingSpec spec, JsonMapper json) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.spec = Objects.requireNonNull(spec, "spec");
        this.client = new OpenAiCompatibleClient(settings.client(), json);
    }

    /** The space this client embeds for. */
    public EmbeddingSpec spec() {
        return spec;
    }

    /** Served model name, as sent in requests. */
    public String model() {
        return settings.model();
    }

    /**
     * Embeds text to be stored (chunks, summaries, hypothetical questions), in input order, through
     * the spec's document template. Text must not be blank: an embedding of nothing matches
     * everything poorly and pollutes search.
     */
    public List<float[]> embedDocuments(List<String> texts) {
        return embed(texts, spec::documentInput);
    }

    /** Embeds search queries through the given query format, in input order. */
    public List<float[]> embedQueries(QuerySpec query, List<String> queries) {
        return embed(queries, query::apply);
    }

    public float[] embedQuery(QuerySpec query, String text) {
        return embedQueries(query, List.of(text)).getFirst();
    }

    /**
     * Embeds model inputs that already went through a template, in input order. For callers that
     * build the input themselves: canary checks, which use a stored space's templates.
     */
    public List<float[]> embedInputs(List<String> inputs) {
        return embed(inputs, UnaryOperator.identity());
    }

    @Override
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
        int batchSize = settings.batchSize();
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (int from = 0; from < texts.size(); from += batchSize) {
            List<String> batch = texts.subList(from, Math.min(from + batchSize, texts.size()))
                    .stream().map(input).toList();
            EmbeddingResponse response = client.post("/embeddings",
                    new EmbeddingRequest(settings.model(), batch, "float"), EmbeddingResponse.class);
            vectors.addAll(check(response, batch.size()));
        }
        LOG.debug("Embedded {} texts with {} in {} ms", texts.size(), settings.model(),
                (System.nanoTime() - start) / 1_000_000);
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
            if (item.embedding() == null || item.embedding().length != spec.dimension()) {
                throw new LlmException.Rejected("Model " + settings.model() + " returned "
                        + (item.embedding() == null ? 0 : item.embedding().length)
                        + " dimensions but embedding space " + spec.name() + " has " + spec.dimension());
            }
            vectors.add(spec.normalized() ? normalize(item.embedding()) : checkFinite(item.embedding()));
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