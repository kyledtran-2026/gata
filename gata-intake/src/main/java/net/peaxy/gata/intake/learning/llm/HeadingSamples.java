package net.peaxy.gata.intake.learning.llm;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import net.peaxy.gata.intake.learning.induction.HeadingCandidate;
import net.peaxy.gata.intake.learning.induction.HeadingShape;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * What the model is shown of the training documents' headings (claude/extraction-learning-plan.md,
 * section 5): the candidates counted by shape, and a sample of them.
 *
 * <p>The sample is spread over shapes before documents: a manual has hundreds of "6-4.1" paragraphs
 * and a handful of appendices, and a sample taken in document order would show the model the
 * paragraphs only. Each shape gets an equal share of the limit, a shape with fewer candidates
 * leaving its unused share to the others, and within a shape the picks are spaced evenly through
 * the documents, so the sample shows how a shape looks early and late. The sample is listed in
 * document order, where a heading's neighbours show its place in the outline.
 */
public final class HeadingSamples {

    /** The shape of a title with no number or keyword. */
    static final String UNNUMBERED = "title without a number";

    /** Examples kept per shape in the counts. */
    static final int SHAPE_EXAMPLES = 3;

    /**
     * Candidates of one shape.
     *
     * @param shape      "CHAPTER N", "N-N.N", "(l)", or {@link #UNNUMBERED}
     * @param titles     title blocks of this shape
     * @param paragraphs paragraphs that start with it
     */
    public record Shape(String shape, int titles, int paragraphs, List<String> examples) {

        public Shape {
            examples = List.copyOf(examples);
        }

        public int count() {
            return titles + paragraphs;
        }
    }

    /**
     * One sampled candidate.
     *
     * @param page  1-based page number
     * @param found whether the structure it is checked against made it a heading
     */
    public record Sample(String text, ExtractionProfile.Source source, String shape, String document, int page,
                         boolean found) {
    }

    private HeadingSamples() {
    }

    /** The shape a candidate is counted under. */
    public static String shapeOf(HeadingCandidate c) {
        HeadingShape s = c.shape();
        if (s == null) {
            return UNNUMBERED;
        }
        if (s.keyword() == null) {
            return s.code();
        }
        String keyword = s.keyword().name();
        String printed = switch (s.keywordCase() == null ? HeadingShape.KeywordCase.UPPER : s.keywordCase()) {
            case UPPER -> keyword;
            case TITLE -> keyword.charAt(0) + keyword.substring(1).toLowerCase(Locale.ROOT);
            case LOWER -> keyword.toLowerCase(Locale.ROOT);
        };
        return printed + " " + s.code();
    }

    /** Candidates counted by shape, the most common first; ties in the order first seen. */
    public static List<Shape> shapes(List<HeadingCandidate> candidates) {
        Map<String, int[]> counts = new LinkedHashMap<>();
        Map<String, List<String>> examples = new LinkedHashMap<>();
        for (HeadingCandidate c : candidates) {
            String shape = shapeOf(c);
            int[] n = counts.computeIfAbsent(shape, k -> new int[2]);
            n[c.source() == ExtractionProfile.Source.TITLE ? 0 : 1]++;
            List<String> e = examples.computeIfAbsent(shape, k -> new ArrayList<>());
            if (e.size() < SHAPE_EXAMPLES && !e.contains(c.text())) {
                e.add(c.text());
            }
        }
        List<Shape> out = new ArrayList<>();
        counts.forEach((shape, n) -> out.add(new Shape(shape, n[0], n[1], examples.get(shape))));
        // Stable: equal counts keep the order first seen.
        out.sort(Comparator.comparingInt(Shape::count).reversed());
        return out;
    }

    /**
     * Up to {@code max} candidates, spread over shapes and spaced through each shape, in document
     * order.
     *
     * @param candidates every training candidate, each document's in its order
     * @param documents  file names by document id
     * @param found      whether a candidate was made a heading by the structure compared against
     */
    public static List<Sample> sample(List<HeadingCandidate> candidates, Map<UUID, String> documents,
                                      Predicate<HeadingCandidate> found, int max) {
        if (max <= 0) {
            return List.of();
        }
        Map<String, List<Integer>> byShape = new LinkedHashMap<>();
        for (int i = 0; i < candidates.size(); i++) {
            byShape.computeIfAbsent(shapeOf(candidates.get(i)), k -> new ArrayList<>()).add(i);
        }
        Map<String, Integer> quota = quotas(byShape, max);

        boolean[] picked = new boolean[candidates.size()];
        byShape.forEach((shape, indexes) -> {
            for (int index : spaced(indexes, quota.get(shape))) {
                picked[index] = true;
            }
        });
        List<Sample> out = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            if (picked[i]) {
                HeadingCandidate c = candidates.get(i);
                out.add(new Sample(c.text(), c.source(), shapeOf(c), documents.getOrDefault(c.documentId(), "?"),
                        c.pageIdx() + 1, found.test(c)));
            }
        }
        return out;
    }

    /** Equal shares of {@code max}; a shape with fewer candidates than its share gives the rest to the others. */
    static Map<String, Integer> quotas(Map<String, List<Integer>> byShape, int max) {
        Map<String, Integer> quota = new LinkedHashMap<>();
        byShape.keySet().forEach(shape -> quota.put(shape, 0));
        int left = max;
        boolean grew = true;
        while (left > 0 && grew) {
            grew = false;
            for (Map.Entry<String, List<Integer>> e : byShape.entrySet()) {
                if (left == 0) {
                    break;
                }
                int q = quota.get(e.getKey());
                if (q < e.getValue().size()) {
                    quota.put(e.getKey(), q + 1);
                    left--;
                    grew = true;
                }
            }
        }
        return quota;
    }

    /** {@code n} of the indexes, evenly spaced from the first; all of them when there are no more than n. */
    static List<Integer> spaced(List<Integer> indexes, int n) {
        if (n >= indexes.size()) {
            return indexes;
        }
        List<Integer> out = new ArrayList<>(n);
        for (int k = 0; k < n; k++) {
            out.add(indexes.get((int) ((long) k * indexes.size() / n)));
        }
        return out;
    }
}
