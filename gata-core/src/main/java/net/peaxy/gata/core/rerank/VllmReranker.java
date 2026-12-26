package net.peaxy.gata.core.rerank;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.core.llm.OpenAiCompatibleClient;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A reranking model behind vLLM's {@code POST /v1/rerank}.
 *
 * <p>The server wraps query and passage in the model's prompt template. A server started without it
 * still answers, with meaningless scores, so check it with {@link RerankProbe} before using it.
 *
 * <p>Thread-safe; it keeps its connections open between calls.
 */
public final class VllmReranker implements Reranker, AutoCloseable {

    static final String PATH = "/rerank";
    /** A longer query is cut, so query and passage together stay within the server's input limit. */
    static final int MAX_QUERY_CHARS = 1500;

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Response(@Nullable List<Result> results) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Result(@Nullable Integer index, @JsonProperty("relevance_score") @Nullable Double relevanceScore) {
    }

    private final OpenAiCompatibleClient client;
    private final String model;

    /** @param client its base URL includes /v1; closed with this object */
    public VllmReranker(OpenAiCompatibleClient client, String model) {
        this.client = Objects.requireNonNull(client, "client");
        this.model = Objects.requireNonNull(model, "model");
    }

    @Override
    public List<Double> score(String query, List<String> passages) {
        if (query.isBlank()) {
            throw new IllegalArgumentException("query is blank");
        }
        if (passages.isEmpty()) {
            return List.of();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("query", RerankPassage.cut(query.strip(), MAX_QUERY_CHARS));
        body.put("documents", passages);
        return scores(client.post(PATH, body, Response.class), passages.size());
    }

    public String model() {
        return model;
    }

    @Override
    public void close() {
        client.close();
    }

    /**
     * The scores by passage. The server sorts its results by score, so each is placed by its index. A
     * passage without a score would silently rank last; an incomplete answer is refused instead.
     */
    private List<Double> scores(@Nullable Response response, int passages) {
        List<Result> results = response == null || response.results() == null ? List.of() : response.results();
        Double[] scores = new Double[passages];
        for (Result r : results) {
            if (r == null || r.index() == null || r.index() < 0 || r.index() >= passages || scores[r.index()] != null
                    || r.relevanceScore() == null || !Double.isFinite(r.relevanceScore())) {
                throw new LlmException.Rejected("Reranker " + model + " returned an unusable result: " + r);
            }
            scores[r.index()] = r.relevanceScore();
        }
        if (results.size() != passages) {
            throw new LlmException.Rejected("Reranker " + model + " scored " + results.size() + " of " + passages
                    + " passages");
        }
        return List.copyOf(Arrays.asList(scores));
    }
}
