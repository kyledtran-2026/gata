package local.kdt.gata.search;

import local.kdt.gata.search.ChunkSearchRepository.ChunkDetail;
import local.kdt.gata.search.EvaluationSet.Question;
import local.kdt.gata.search.SearchService.ProjectInstruction;
import local.kdt.gata.search.SearchService.SpaceInfo;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Scores retrieval against a question set: for each question and mode, the rank of the first chunk
 * that answers it, and per mode the hit rate at 1, 3, 5, 10 and k and the mean reciprocal rank.
 * <p>
 * Each question is retrieved once (every list, at the hybrid candidate depth) and all modes are
 * ranked from that, so VECTOR, KEYWORD and HYBRID are compared on the same candidates and the
 * query is embedded once. Questions are searched with {@code gata.search.question-weight} and
 * every stored question per chunk. The report carries what the numbers depend on (space
 * fingerprint, instruction hashes, chunker versions, k, fusion constant, question weight), so two
 * reports can be compared knowing what changed between them.
 */
@Service
public class EvaluationService {

    static final int DEFAULT_K = 20;
    static final int MAX_QUESTIONS = 1000;
    static final int TOP_SHOWN = 3;

    /**
     * @param questionWeight weight of the generated-question list; 0 when questions were not searched
     * @param maxQuestions   questions per chunk searched
     */
    public record Context(List<UUID> projects, int k, int rrfK, double questionWeight, int maxQuestions,
                          @Nullable SpaceInfo space, List<ProjectInstruction> instructions,
                          List<String> chunkerVersions) {
    }

    /** A result as the report shows it: enough to see why it was (not) relevant. */
    public record ShownHit(int rank, String document, List<String> pages, String section, String kind,
                           boolean relevant) {
    }

    /**
     * @param firstRelevant per mode, rank of the first relevant chunk; 0 when none in the top k
     * @param top           per mode, the first results
     */
    public record QuestionReport(String id, String question, Map<SearchMode, Integer> firstRelevant,
                                 Map<SearchMode, List<ShownHit>> top) {
    }

    public record EvaluationReport(Context context, Map<SearchMode, ModeSummary> summary,
                                   List<QuestionReport> questions, long tookMs) {
    }

    private final SearchService search;
    private final ChunkSearchRepository repository;
    private final YAMLMapper yaml = new YAMLMapper();

    public EvaluationService(SearchService search, ChunkSearchRepository repository) {
        this.search = search;
        this.repository = repository;
    }

    /** Parses a YAML or JSON question set (JSON is YAML), so a file can be posted as it is kept. */
    public EvaluationSet parse(String body) {
        try {
            EvaluationSet set = yaml.readValue(body, EvaluationSet.class);
            if (set == null) {
                throw new SearchException.Invalid("The question set is empty");
            }
            return set;
        } catch (JacksonException e) {
            throw new SearchException.Invalid("Unreadable question set: " + e.getOriginalMessage());
        }
    }

    public EvaluationReport evaluate(EvaluationSet set) {
        long start = System.nanoTime();
        List<Question> questions = validate(set);
        List<SearchMode> modes = set.modes() == null || set.modes().isEmpty() ? List.of(SearchMode.values())
                : List.copyOf(new LinkedHashSet<>(set.modes()));
        // Validates projects and k with the search rules and fills the question defaults; the text is a placeholder.
        SearchService.Query base = search.query("evaluate", set.projects(), SearchMode.HYBRID,
                set.k() == null ? DEFAULT_K : set.k(), null, null);
        int k = base.limit();
        double questionWeight = base.questionWeight();
        // VECTOR alone needs no keyword list and KEYWORD alone needs no embedding.
        SearchMode retrieveMode = modes.contains(SearchMode.HYBRID)
                || modes.contains(SearchMode.VECTOR) && modes.contains(SearchMode.KEYWORD) ? SearchMode.HYBRID
                : modes.getFirst();
        int candidates = search.candidates(SearchMode.HYBRID, questionWeight, k);

        Map<SearchMode, List<Integer>> ranks = new EnumMap<>(SearchMode.class);
        modes.forEach(m -> ranks.put(m, new ArrayList<>()));
        List<QuestionReport> reports = new ArrayList<>();
        SearchService.Retrieval last = null;
        for (Question q : questions) {
            SearchService.Retrieval retrieval = search.retrieve(q.question().strip(), base.projectIds(), retrieveMode,
                    candidates, questionWeight, base.maxQuestions());
            last = retrieval;
            Map<SearchMode, List<Rrf.Fused>> ranked = new EnumMap<>(SearchMode.class);
            Set<UUID> ids = new HashSet<>();
            for (SearchMode mode : modes) {
                List<Rrf.Fused> list = SearchService.rank(mode, retrieval, k, search.rrfK(), questionWeight);
                ranked.put(mode, list);
                list.forEach(f -> ids.add(f.chunkId()));
            }
            Map<UUID, ChunkDetail> details = repository.details(ids);
            Map<SearchMode, Integer> first = new EnumMap<>(SearchMode.class);
            Map<SearchMode, List<ShownHit>> top = new EnumMap<>(SearchMode.class);
            for (SearchMode mode : modes) {
                List<ChunkDetail> chunks = ranked.get(mode).stream().map(f -> details.get(f.chunkId()))
                        .filter(d -> d != null).toList();
                int rank = Relevance.firstRelevant(chunks, q.expect());
                first.put(mode, rank);
                ranks.get(mode).add(rank);
                List<ShownHit> shown = new ArrayList<>();
                for (int i = 0; i < Math.min(TOP_SHOWN, chunks.size()); i++) {
                    ChunkDetail d = chunks.get(i);
                    shown.add(new ShownHit(i + 1, d.document(), d.pageLabels(), d.sectionPath(), d.kind(),
                            Relevance.relevant(d, q.expect())));
                }
                top.put(mode, shown);
            }
            reports.add(new QuestionReport(q.id(), q.question(), first, top));
        }
        Map<SearchMode, ModeSummary> summary = new LinkedHashMap<>();
        modes.forEach(m -> summary.put(m, Relevance.summarize(ranks.get(m), k)));
        Context context = new Context(base.projectIds(), k, search.rrfK(), questionWeight, base.maxQuestions(),
                last == null || last.space() == null ? null : SpaceInfo.of(last.space()),
                last == null ? List.of() : last.instructions(), repository.chunkerVersions(base.projectIds()));
        return new EvaluationReport(context, summary, reports, (System.nanoTime() - start) / 1_000_000);
    }

    /** Every question needs text and an expectation; ids are filled ("q1") and must be unique. */
    static List<Question> validate(EvaluationSet set) {
        List<Question> questions = set.questions();
        if (questions == null || questions.isEmpty()) {
            throw new SearchException.Invalid("questions needs at least one question");
        }
        if (questions.size() > MAX_QUESTIONS) {
            throw new SearchException.Invalid("At most " + MAX_QUESTIONS + " questions per evaluation");
        }
        List<Question> valid = new ArrayList<>(questions.size());
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < questions.size(); i++) {
            Question q = questions.get(i);
            String id = q == null || q.id() == null || q.id().isBlank() ? "q" + (i + 1) : q.id().strip();
            if (q == null || q.question() == null || q.question().isBlank()) {
                throw new SearchException.Invalid("Question " + id + " has no question text");
            }
            if (q.expect() == null || q.expect().isEmpty()) {
                throw new SearchException.Invalid("Question " + id + " has no expect (pages, sections, contains,"
                        + " or documents)");
            }
            if (!ids.add(id)) {
                throw new SearchException.Invalid("Question id " + id + " is used twice");
            }
            valid.add(new Question(id, q.question(), q.expect()));
        }
        return valid;
    }
}
