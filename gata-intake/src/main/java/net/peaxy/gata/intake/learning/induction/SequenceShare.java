package net.peaxy.gata.intake.learning.induction;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * How well a template's matches count up (claude/extraction-learning-plan.md, section 5, step 3):
 * of the matches that have an earlier sibling, the share whose number is one higher than it.
 *
 * <p>Real numbering counts up; text that only looks numbered does not. "4.2" continues "4.1",
 * "B" continues "A", "6-5." continues "6-4."; a sibling is a number with the same values but the
 * last, so "4.1.1" between "4.1" and "4.2" does not interrupt them. A number starting again at its
 * first value (1, or "a") also continues: clauses "(a)", "(b)" restart under each article, and the
 * candidates do not know the article that is their parent. Steps of a vendor manual bound into an
 * appendix ("6 Click OK", "1 Select", "6 Click OK") repeat and jump, and still score low.
 *
 * <p>Counted per document, in document order: a second document starting again at "1" is not a
 * break. This is the same measure as ProfileScore's sequenceShare, but on candidates before any
 * structure is built, so a template is judged before it is tried.
 */
public final class SequenceShare {

    /**
     * @param pairs     matches that had an earlier sibling
     * @param continued of those, matches one higher than their earlier sibling
     */
    public record Result(int pairs, int continued) {

        /** continued / pairs; 0 without pairs, since a scheme that never repeats a level shows no counting. */
        public double share() {
            return pairs == 0 ? 0 : (double) continued / pairs;
        }
    }

    private SequenceShare() {
    }

    /** The share over the candidates the template covers; others are skipped. */
    public static Result of(NumberingTemplate template, List<HeadingCandidate> candidates) {
        Map<UUID, Map<List<Integer>, Integer>> lastByPrefix = new HashMap<>();
        int pairs = 0;
        int continued = 0;
        for (HeadingCandidate c : candidates) {
            if (c.shape() == null || !template.covers(c.shape())) {
                continue;
            }
            int[] key = template.key(c.shape());
            if (key == null || key.length == 0) {
                continue;
            }
            List<Integer> prefix = Arrays.stream(key, 0, key.length - 1).boxed().toList();
            Map<List<Integer>, Integer> last = lastByPrefix.computeIfAbsent(c.documentId(), id -> new HashMap<>());
            Integer previous = last.put(prefix, key[key.length - 1]);
            if (previous != null) {
                pairs++;
                int value = key[key.length - 1];
                if (value == previous + 1 || value == 1) { // counts up, or starts again under a new parent
                    continued++;
                }
            }
        }
        return new Result(pairs, continued);
    }
}
