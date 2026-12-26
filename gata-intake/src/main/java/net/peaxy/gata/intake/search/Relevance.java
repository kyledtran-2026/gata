package net.peaxy.gata.intake.search;

import net.peaxy.gata.intake.search.ChunkSearchRepository.ChunkDetail;
import net.peaxy.gata.intake.search.EvaluationSet.Expect;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/** Whether a chunk answers a question, and the metrics over a question set. Pure, so it is unit tested. */
final class Relevance {

    private Relevance() {
    }

    static boolean relevant(ChunkDetail chunk, Expect expect) {
        if (!expect.documents().isEmpty() && expect.documents().stream().noneMatch(matchesDocument(chunk.document()))) {
            return false;
        }
        boolean located = !expect.pages().isEmpty() || !expect.sections().isEmpty() || !expect.contains().isEmpty();
        if (!located) {
            return true; // documents only: any chunk of them
        }
        String section = lower(chunk.sectionPath());
        String body = lower(chunk.header() + "\n" + chunk.text());
        return expect.pages().stream().anyMatch(p -> chunk.pageLabels().stream().anyMatch(p::equalsIgnoreCase))
                || expect.sections().stream().anyMatch(s -> section.contains(lower(s)))
                || expect.contains().stream().anyMatch(c -> body.contains(lower(c)));
    }

    /** Equal ignoring case, or the expected name without its extension ("TM-1234" for "TM-1234.pdf"). */
    private static Predicate<String> matchesDocument(String filename) {
        String name = lower(filename);
        return expected -> {
            String e = lower(expected);
            return name.equals(e) || name.startsWith(e + ".");
        };
    }

    /** 1-based rank of the first relevant chunk, or 0 when none of them is. */
    static int firstRelevant(List<ChunkDetail> ranked, Expect expect) {
        for (int i = 0; i < ranked.size(); i++) {
            if (relevant(ranked.get(i), expect)) {
                return i + 1;
            }
        }
        return 0;
    }

    /** As {@link #firstRelevant}, for results that stand for several copies: one that answers is enough. */
    static int firstRelevantOf(List<List<ChunkDetail>> ranked, Expect expect) {
        for (int i = 0; i < ranked.size(); i++) {
            if (ranked.get(i).stream().anyMatch(c -> relevant(c, expect))) {
                return i + 1;
            }
        }
        return 0;
    }

    /** The cutoffs reported: 1, 3, 5, 10 and k, those not above k. */
    static List<Integer> cutoffs(int k) {
        List<Integer> cutoffs = new ArrayList<>();
        for (int c : new int[]{1, 3, 5, 10}) {
            if (c < k) {
                cutoffs.add(c);
            }
        }
        cutoffs.add(k);
        return cutoffs;
    }

    static ModeSummary summarize(List<Integer> firstRanks, int k) {
        Map<String, Double> hitRate = new LinkedHashMap<>();
        int n = firstRanks.size();
        for (int cutoff : cutoffs(k)) {
            long hits = firstRanks.stream().filter(r -> r > 0 && r <= cutoff).count();
            hitRate.put("@" + cutoff, n == 0 ? 0 : round((double) hits / n));
        }
        double mrr = n == 0 ? 0 : firstRanks.stream().mapToDouble(r -> r == 0 ? 0 : 1.0 / r).sum() / n;
        int missed = (int) firstRanks.stream().filter(r -> r == 0).count();
        return new ModeSummary(n, hitRate, round(mrr), missed);
    }

    private static double round(double value) {
        return Math.round(value * 10_000) / 10_000.0;
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
