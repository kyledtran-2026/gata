package net.peaxy.gata.core.rerank;

import java.util.List;

/**
 * Scores how well passages answer a query, reading both together. In core, so GATA-CHAT ranks as
 * GATA-IN's evaluation did. Build passages with {@link RerankPassage} and order with {@link Reranking}:
 * other text or another order gives other results from the same model.
 */
public interface Reranker {

    /**
     * One score per passage, in the order given; higher is better. A passage's score does not depend
     * on the passages sent with it.
     *
     * @throws net.peaxy.gata.core.llm.LlmException when the server does not answer, or not usably
     */
    List<Double> score(String query, List<String> passages);
}
