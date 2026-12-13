package net.peaxy.gata.intake.embedding.space;

import net.peaxy.gata.intake.embedding.Vectors;

import java.util.ArrayList;
import java.util.List;

/**
 * How closely a server reproduced a space's canaries.
 *
 * @param minCosine     lowest cosine between a canary's new vector and its reference
 * @param worstCanaryNo the canary with that cosine
 * @param passed        whether minCosine reached the space's threshold
 * @param cosines       one per canary, in canary order
 */
public record CanaryResult(double minCosine, int worstCanaryNo, boolean passed, List<Double> cosines) {

    public CanaryResult {
        cosines = List.copyOf(cosines);
    }

    /** Compares new vectors with the references, in canary order. */
    public static CanaryResult compare(List<Canary> canaries, List<float[]> vectors, double minCanaryCosine) {
        if (canaries.isEmpty() || canaries.size() != vectors.size()) {
            throw new IllegalArgumentException(canaries.size() + " canaries but " + vectors.size() + " vectors");
        }
        List<Double> cosines = new ArrayList<>(canaries.size());
        double min = Double.POSITIVE_INFINITY;
        int worst = 0;
        for (int i = 0; i < canaries.size(); i++) {
            Canary canary = canaries.get(i);
            float[] now = vectors.get(i);
            // A length change is a different model, not a small drift: report it as no similarity.
            double cos = now.length == canary.reference().length ? Vectors.cosine(canary.reference(), now) : 0;
            cosines.add(cos);
            if (cos < min) {
                min = cos;
                worst = canary.canaryNo();
            }
        }
        return new CanaryResult(min, worst, min >= minCanaryCosine, cosines);
    }
}
