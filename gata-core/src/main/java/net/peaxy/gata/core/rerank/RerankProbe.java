package net.peaxy.gata.core.rerank;

import java.util.List;

/**
 * Whether a reranker's scores mean something: a passage that answers a fixed question must score
 * clearly above one that does not.
 *
 * <p>A model served without its prompt template or its overrides answers normally and orders passages
 * at random. No error shows it, so both applications probe a server before they use it.
 *
 * @param right score of the passage that answers
 * @param wrong score of the passage that does not
 */
public record RerankProbe(double right, double wrong) {

    /** Least distance between the two. Qwen3-Reranker-0.6B gives 1.000 and 0.000. */
    static final double MIN_DISTANCE = 0.3;

    static final String QUERY = "How much coolant does a PACCAR PX-9 engine hold?";
    static final String RIGHT = "Cooling system. Coolant capacity of the PACCAR PX-9 engine, engine only: 16.5 quarts (15.6 liters).";
    static final String WRONG = "The upper bunk ladder must not carry more than its rated load. Fold the ladder before driving.";

    /** @throws net.peaxy.gata.core.llm.LlmException when the server does not answer, or not usably */
    public static RerankProbe of(Reranker reranker) {
        List<Double> scores = reranker.score(QUERY, List.of(WRONG, RIGHT));
        return new RerankProbe(scores.get(1), scores.get(0));
    }

    public boolean passed() {
        return right > 0.5 && wrong < 0.5 && right - wrong >= MIN_DISTANCE;
    }
}
