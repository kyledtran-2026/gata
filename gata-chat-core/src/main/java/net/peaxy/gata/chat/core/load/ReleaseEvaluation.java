package net.peaxy.gata.chat.core.load;

import net.peaxy.gata.chat.core.load.EvaluationResult.Score;
import net.peaxy.gata.chat.core.store.LoadedRelease;
import net.peaxy.gata.chat.core.store.QuestionHit;
import net.peaxy.gata.chat.core.store.ReleaseIndex;
import net.peaxy.gata.core.embedding.EmbeddingClient;
import net.peaxy.gata.core.release.ChunkRecord;
import net.peaxy.gata.core.release.DocumentRecord;
import net.peaxy.gata.core.release.Evaluation.Baseline;
import net.peaxy.gata.core.release.EvaluationRecord;
import net.peaxy.gata.core.release.EvaluationRecord.Expect;
import net.peaxy.gata.core.search.QueryCodes;
import net.peaxy.gata.core.search.Ranked;
import net.peaxy.gata.core.search.Ranking;
import net.peaxy.gata.core.search.Rrf;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Runs a release's evaluation set on its new store and compares the scores with the manifest's
 * baseline. A drop shows that this install searches differently from GATA-Intake, whose settings the
 * release was tuned with.
 *
 * <p>Retrieves and scores as GATA-Intake's evaluation does: each question is embedded once, its lists
 * are read once at the same depth, and every setting is ranked from them by gata-core's
 * {@link Ranking}. Only then does a difference in scores mean a difference in search.
 */
final class ReleaseEvaluation {

    /** GATA-Intake's fusion constant and candidates per result, which every baseline is measured with. */
    static final int RRF_K = 60;
    static final int CANDIDATES_PER_RESULT = 3;

    private final ReleaseIndex index;
    private final EmbeddingClient embeddings;
    private final double margin;

    ReleaseEvaluation(ReleaseIndex index, EmbeddingClient embeddings, double margin) {
        this.index = index;
        this.embeddings = embeddings;
        this.margin = margin;
    }

    EvaluationResult run(List<EvaluationRecord> questions, List<Baseline> baselines) {
        LoadedRelease release = index.release();
        List<float[]> vectors = embeddings.embedQueries(
                release.manifest().embeddingSpace().querySpec(release.project().queryInstruction()),
                questions.stream().map(EvaluationRecord::question).toList());
        // Per baseline, the rank of the first relevant chunk of every question; 0 when there is none.
        List<List<Integer>> ranks = baselines.stream().<List<Integer>>map(b -> new ArrayList<>()).toList();
        for (int q = 0; q < questions.size(); q++) {
            List<Integer> first = firstRelevant(questions.get(q), vectors.get(q), baselines);
            for (int b = 0; b < baselines.size(); b++) {
                ranks.get(b).add(first.get(b));
            }
        }
        List<Score> scores = new ArrayList<>();
        for (int b = 0; b < baselines.size(); b++) {
            scores.add(score(baselines.get(b), ranks.get(b), margin));
        }
        return new EvaluationResult(questions.size(), margin, scores);
    }

    private List<Integer> firstRelevant(EvaluationRecord question, float[] vector, List<Baseline> baselines) {
        String text = question.question().strip();
        int candidates = CANDIDATES_PER_RESULT * baselines.stream().mapToInt(Baseline::k).max().orElseThrow();
        List<Ranked> content = index.content(vector, candidates);
        List<Ranked> keywords = index.keywords(text, QueryCodes.of(text), candidates);
        // A chunk's closest question among its first 5 is not its closest of all, so each count has its own list.
        Map<Integer, List<UUID>> byQuestionCount = new HashMap<>();
        List<List<UUID>> results = new ArrayList<>();
        Set<UUID> chunkIds = new HashSet<>();
        for (Baseline b : baselines) {
            List<UUID> matched = b.questionWeight() == 0 || b.maxQuestions() == 0 ? List.of()
                    : byQuestionCount.computeIfAbsent(b.maxQuestions(), n ->
                            index.questions(vector, n, candidates).stream().map(QuestionHit::chunkId).toList());
            List<UUID> ranked = Ranking.rank(b.mode(), content, matched, keywords, b.k(), RRF_K, b.questionWeight())
                    .stream().map(Rrf.Fused::chunkId).toList();
            results.add(ranked);
            chunkIds.addAll(ranked);
        }
        Map<UUID, ChunkRecord> chunks = index.chunks(chunkIds);
        Map<UUID, DocumentRecord> documents = index.documents(
                chunks.values().stream().map(ChunkRecord::documentId).distinct().toList());
        return results.stream().map(ranked -> {
            for (int i = 0; i < ranked.size(); i++) {
                ChunkRecord chunk = chunks.get(ranked.get(i));
                if (answers(question.expect(), chunk, documents.get(chunk.documentId()).originalFilename())) {
                    return i + 1;
                }
            }
            return 0;
        }).toList();
    }

    /** The matching rules of release-format.md section 6, evaluation.ndjson. */
    static boolean answers(Expect expect, ChunkRecord chunk, String filename) {
        String file = lower(filename);
        if (!expect.documents().isEmpty() && expect.documents().stream().map(ReleaseEvaluation::lower)
                .noneMatch(d -> file.equals(d) || file.startsWith(d + "."))) {
            return false;
        }
        String section = lower(chunk.sectionPath());
        String body = lower(chunk.header() + "\n" + chunk.text());
        return expect.pages().stream().anyMatch(p -> chunk.pageLabels().stream().anyMatch(p::equalsIgnoreCase))
                || expect.sections().stream().anyMatch(s -> section.contains(lower(s)))
                || expect.contains().stream().anyMatch(c -> body.contains(lower(c)));
    }

    /** Scores the same cutoffs as the baseline, rounded as GATA-Intake rounds them. */
    static Score score(Baseline baseline, List<Integer> firstRanks, double margin) {
        int n = firstRanks.size();
        List<String> warnings = new ArrayList<>();
        SortedMap<Integer, Double> hitRate = new TreeMap<>();
        baseline.hitRate().forEach((cutoff, expected) -> {
            double actual = round((double) firstRanks.stream().filter(r -> r > 0 && r <= cutoff).count() / n);
            hitRate.put(cutoff, actual);
            compare(baseline, "hit rate at " + cutoff, actual, expected, margin, warnings);
        });
        double mrr = round(firstRanks.stream().mapToDouble(r -> r == 0 ? 0 : 1.0 / r).sum() / n);
        compare(baseline, "mean reciprocal rank", mrr, baseline.mrr(), margin, warnings);
        return new Score(baseline, hitRate, mrr, (int) firstRanks.stream().filter(r -> r == 0).count(), warnings);
    }

    private static void compare(Baseline baseline, String metric, double actual, double expected, double margin,
                                List<String> warnings) {
        // Rounded again: 0.85 - 0.80 is slightly more than 0.05 in binary.
        if (round(expected - actual) > margin) {
            warnings.add("%s: %s is %s, the baseline is %s".formatted(baseline.setting(), metric, actual, expected));
        }
    }

    private static double round(double value) {
        return Math.round(value * 10_000) / 10_000.0;
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
