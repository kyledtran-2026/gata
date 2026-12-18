package net.peaxy.gata.intake.embedding;

import net.peaxy.gata.core.embedding.EmbeddingClient;
import net.peaxy.gata.core.embedding.QuerySpec;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * GATA-IN's embeddings: the core {@link EmbeddingClient} for the configured model, plus the query
 * instruction a project uses. Kept as a service so step 700, canary checks, and search keep one
 * injection point; the requests and checks themselves are the client's, shared with GATA-CHAT.
 */
@Service
public class EmbeddingService {

    private final EmbeddingClient client;
    private final EmbeddingProperties props;

    public EmbeddingService(EmbeddingClient client, EmbeddingProperties props) {
        this.client = client;
        this.props = props;
    }

    /** Vector length of the configured model. */
    public int dimension() {
        return client.spec().dimension();
    }

    /** Served name of the configured model, as sent in requests. */
    public String model() {
        return client.model();
    }

    /** Query format for a project's instruction; null or blank uses the default instruction. */
    public QuerySpec querySpec(String instruction) {
        return props.querySpec(instruction);
    }

    /** @see EmbeddingClient#embedDocuments */
    public List<float[]> embedDocuments(List<String> texts) {
        return client.embedDocuments(texts);
    }

    /** @see EmbeddingClient#embedQueries */
    public List<float[]> embedQueries(QuerySpec spec, List<String> queries) {
        return client.embedQueries(spec, queries);
    }

    public float[] embedQuery(QuerySpec spec, String query) {
        return client.embedQuery(spec, query);
    }

    /** @see EmbeddingClient#embedInputs */
    public List<float[]> embedInputs(List<String> inputs) {
        return client.embedInputs(inputs);
    }
}
