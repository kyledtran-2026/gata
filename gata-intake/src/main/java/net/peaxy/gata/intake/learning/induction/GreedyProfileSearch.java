package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import net.peaxy.gata.intake.learning.induction.ProfileDraft.DraftRule;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Chooses which induced options a profile takes (claude/extraction-learning-plan.md, section 5,
 * step 6): greedy forward selection against the mean training score.
 *
 * <p>Starting from a profile with no heading rules, each round tries every move still open and
 * keeps the one with the largest gain:
 * <ul>
 * <li>add a rule the inducer kept, with its suggested parameters;</li>
 * <li>switch a chosen rule between title blocks only and run-in in paragraphs;</li>
 * <li>give a chosen rule another of its depths;</li>
 * <li>add {@code bodyTitles}, {@code pageLabels} or {@code prefixSequence} when offered;</li>
 * <li>switch {@code unnumberedTitles} between HEADING and BODY.</li>
 * </ul>
 * It stops when no move gains {@link #MIN_GAIN}, or when the evaluation budget is spent. Greedy
 * search can miss a pair of moves that only help together, but a family's rules are mostly
 * independent (chapters do not need paragraphs to score), and every evaluation rebuilds every
 * training document, so an exhaustive search is out of reach.
 *
 * <p>Ties keep the move tried first, and moves are tried in a fixed order, so the same samples give
 * the same profile. A draft scored once is not scored again.
 */
public final class GreedyProfileSearch {

    /** A move must raise the mean training score by this much to be kept. */
    static final double MIN_GAIN = 0.005;

    /** Scores a draft: the mean training score of the profile it describes. */
    @FunctionalInterface
    public interface Scorer {
        double score(ProfileDraft draft);
    }

    /** One kept move. */
    public record Step(String move, double score, double gain) {
    }

    /**
     * @param score       the best draft's mean training score
     * @param evaluations drafts scored, the start included
     * @param exhausted   the search stopped at the evaluation budget, not for lack of gain
     */
    public record Result(ProfileDraft best, double score, int evaluations, List<Step> steps, boolean exhausted) {

        public Result {
            steps = List.copyOf(steps);
        }
    }

    private record Move(String name, ProfileDraft draft) {
    }

    private GreedyProfileSearch() {
    }

    /**
     * @param heartbeat called before every evaluation; may throw to stop the search
     */
    public static Result search(ProfileDraft start, RuleInducer.Induction induction, Scorer scorer, int maxEvaluations,
                                Runnable heartbeat) {
        Map<Map<String, Object>, Double> scored = new HashMap<>();
        int[] evaluations = {0};
        heartbeat.run();
        ProfileDraft best = start;
        double bestScore = score(start, scorer, scored, evaluations);
        List<Step> steps = new ArrayList<>();
        boolean exhausted = false;

        while (true) {
            Move winner = null;
            double winnerScore = bestScore;
            for (Move move : moves(best, induction)) {
                if (evaluations[0] >= maxEvaluations && !scored.containsKey(move.draft().tree())) {
                    exhausted = true;
                    break;
                }
                if (!scored.containsKey(move.draft().tree())) {
                    heartbeat.run();
                }
                double s = score(move.draft(), scorer, scored, evaluations);
                if (s > winnerScore) { // strictly: a tie keeps the move tried first
                    winner = move;
                    winnerScore = s;
                }
            }
            if (winner == null || winnerScore - bestScore < MIN_GAIN) {
                break;
            }
            steps.add(new Step(winner.name(), winnerScore, winnerScore - bestScore));
            best = winner.draft();
            bestScore = winnerScore;
            if (exhausted) {
                break;
            }
        }
        return new Result(best, bestScore, evaluations[0], steps, exhausted);
    }

    private static double score(ProfileDraft draft, Scorer scorer, Map<Map<String, Object>, Double> scored,
                                int[] evaluations) {
        Map<String, Object> key = draft.tree();
        Double known = scored.get(key);
        if (known != null) {
            return known;
        }
        evaluations[0]++;
        double s = scorer.score(draft);
        scored.put(key, s);
        return s;
    }

    /** Every move open from the draft, in a fixed order: additions first, then changes. */
    static List<Move> moves(ProfileDraft draft, RuleInducer.Induction induction) {
        List<Move> moves = new ArrayList<>();
        for (RuleOption option : induction.rules()) {
            if (draft.rules().stream().noneMatch(r -> r.option().equals(option))) {
                moves.add(new Move("add " + option.template().name(),
                        draft.withRule(new DraftRule(option, option.paragraphs(), option.depth()))));
            }
        }
        if (induction.bodyTitles() != null && draft.bodyTitles() == null) {
            moves.add(new Move("add bodyTitles", draft.withBodyTitles(induction.bodyTitles())));
        }
        if (induction.pageLabels() != null && draft.pageLabels() == null) {
            moves.add(new Move("add pageLabels", draft.withPageLabels(induction.pageLabels())));
        }
        if (induction.offerPrefixSequence() && !draft.prefixSequence()) {
            moves.add(new Move("set prefixSequence", draft.withPrefixSequence(true)));
        }
        for (DraftRule rule : draft.rules()) {
            String name = rule.option().template().name();
            moves.add(new Move((rule.paragraphs() ? "titles only for " : "run-in paragraphs for ") + name,
                    draft.withRule(new DraftRule(rule.option(), !rule.paragraphs(), rule.depth()))));
            for (int depth : rule.option().depths()) {
                if (depth != rule.depth()) {
                    moves.add(new Move((rule.option().template().usesDepthOffset() ? "depthOffset " : "depth ") + depth
                            + " for " + name, draft.withRule(new DraftRule(rule.option(), rule.paragraphs(), depth))));
                }
            }
        }
        ExtractionProfile.UnnumberedTitles other = draft.unnumberedTitles() == ExtractionProfile.UnnumberedTitles.HEADING
                ? ExtractionProfile.UnnumberedTitles.BODY : ExtractionProfile.UnnumberedTitles.HEADING;
        moves.add(new Move("unnumberedTitles " + other, draft.withUnnumberedTitles(other)));
        return moves;
    }
}
