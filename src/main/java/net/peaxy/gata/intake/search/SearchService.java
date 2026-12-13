package net.peaxy.gata.intake.search;

import net.peaxy.gata.intake.embedding.EmbeddingProperties;
import net.peaxy.gata.intake.embedding.EmbeddingService;
import net.peaxy.gata.intake.embedding.QuerySpec;
import net.peaxy.gata.intake.embedding.instruction.ProjectQueryInstructionRepository;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import net.peaxy.gata.intake.search.ChunkSearchRepository.ChunkDetail;
import net.peaxy.gata.intake.search.ChunkSearchRepository.QuestionHit;
import net.peaxy.gata.intake.search.ChunkSearchRepository.Ranked;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;

/**
 * Searches active chunks of one or more projects through three retrievals: the chunks' content
 * vectors, the vectors of the questions step 60 wrote for them, and keywords.
 * <p>
 * The query is embedded in the ACTIVE space with each project's own instruction: projects that
 * share an instruction share one query vector, and projects with different instructions are
 * searched with their own vector, the lists merged by distance (same space, so distances compare).
 * One query vector serves both vector retrievals: questions were embedded as documents, so a query
 * meets them the way it meets chunk text.
 * <p>
 * <b>Questions.</b> The question list is fused with weight {@code questionWeight} (request, or
 * {@code gata.search.question-weight}); content and keywords weigh 1. A chunk found only through a
 * question can enter the results, but a chunk found by its content and its questions scores from
 * both, so a question alone ranks lower than agreement. Weight 0 skips the question query, which
 * makes VECTOR exactly content distance and HYBRID exactly content plus keywords.
 */
@Service
public class SearchService {

    /** Most questions a chunk can have (extraction profile {@code questions.perChunk} is at most 20). */
    static final int MAX_QUESTIONS = 20;

    /**
     * What a search asks for, after defaults.
     *
     * @param questionWeight weight of the question list in fusion; 0 does not search questions
     * @param maxQuestions   only questions numbered up to this are searched (1–20)
     */
    public record Query(String text, List<UUID> projectIds, SearchMode mode, int limit, double questionWeight,
                        int maxQuestions) {
    }

    public record SpaceInfo(short id, String name, String fingerprint) {
        static SpaceInfo of(EmbeddingSpace space) {
            return new SpaceInfo(space.id(), space.name(), space.fingerprint());
        }
    }

    /** The instruction a project's queries were embedded with, by hash (the text is on the project). */
    public record ProjectInstruction(UUID projectId, String instructionSha256, boolean projectDefault) {
    }

    public record SearchResult(String query, SearchMode mode, int limit, double questionWeight, int maxQuestions,
                               @Nullable SpaceInfo space, List<ProjectInstruction> instructions, List<String> codes,
                               List<SearchHit> hits, long tookMs) {
    }

    /** The candidate lists of one query; a list is empty when its retrieval did not run. */
    record Retrieval(@Nullable EmbeddingSpace space, List<ProjectInstruction> instructions, List<String> codes,
                     List<Ranked> content, List<QuestionHit> questions, List<Ranked> keyword) {

        Retrieval withQuestions(List<QuestionHit> list) {
            return new Retrieval(space, instructions, codes, content, list, keyword);
        }
    }

    /**
     * One query's lists with a question list per {@code maxQuestions} value: the evaluation grid
     * ranks every setting from these without embedding the query or reading content and keywords
     * again. Each count needs its own question query, because a chunk's closest question among its
     * first 5 is not its closest among all of them.
     *
     * @param base      content and keyword lists, with no questions
     * @param questions question list by maxQuestions
     */
    record Retrievals(Retrieval base, Map<Integer, List<QuestionHit>> questions) {

        Retrievals {
            questions = Map.copyOf(questions);
        }

        /** The retrieval with the question list of this count; empty when it was not searched. */
        Retrieval forMax(int maxQuestions) {
            return base.withQuestions(questions.getOrDefault(maxQuestions, List.of()));
        }
    }

    private final ChunkSearchRepository repository;
    private final EmbeddingSpaceService spaces;
    private final EmbeddingService embeddings;
    private final EmbeddingProperties embeddingProps;
    private final ProjectQueryInstructionRepository instructions;
    private final SearchProperties props;

    public SearchService(ChunkSearchRepository repository, EmbeddingSpaceService spaces, EmbeddingService embeddings,
                         EmbeddingProperties embeddingProps, ProjectQueryInstructionRepository instructions,
                         SearchProperties props) {
        this.repository = repository;
        this.spaces = spaces;
        this.embeddings = embeddings;
        this.embeddingProps = embeddingProps;
        this.instructions = instructions;
        this.props = props;
    }

    /** Rejects a question weight outside 0 to 1 (NaN included); shared with the evaluation grid. */
    static double checkQuestionWeight(double weight) {
        if (!(weight >= 0 && weight <= 1)) {
            throw new SearchException.Invalid("questionWeight must be between 0 and 1");
        }
        return weight;
    }

    /** Rejects a question count outside 1 to 20; shared with the evaluation grid. */
    static int checkMaxQuestions(int max) {
        if (max < 1 || max > MAX_QUESTIONS) {
            throw new SearchException.Invalid("maxQuestions must be between 1 and " + MAX_QUESTIONS);
        }
        return max;
    }

    /**
     * Fills defaults and validates: text present, projects present and not deleted, limit in
     * range, question weight 0 to 1, maxQuestions 1 to 20.
     */
    public Query query(@Nullable String text, @Nullable List<UUID> projectIds, @Nullable SearchMode mode,
                       @Nullable Integer limit, @Nullable Double questionWeight, @Nullable Integer maxQuestions) {
        if (text == null || text.isBlank()) {
            throw new SearchException.Invalid("query is required");
        }
        if (projectIds == null || projectIds.isEmpty()) {
            throw new SearchException.Invalid("projectIds needs at least one project");
        }
        List<UUID> projects = List.copyOf(new LinkedHashSet<>(projectIds));
        for (UUID project : projects) {
            if (!instructions.projectActive(project)) {
                throw new SearchException.ProjectNotFound(project);
            }
        }
        int k = limit == null ? props.defaultLimit() : limit;
        if (k < 1 || k > props.maxLimit()) {
            throw new SearchException.Invalid("k must be between 1 and " + props.maxLimit());
        }
        double weight = checkQuestionWeight(questionWeight == null ? props.questionWeight() : questionWeight);
        int max = checkMaxQuestions(maxQuestions == null ? MAX_QUESTIONS : maxQuestions);
        return new Query(text.strip(), projects, mode == null ? SearchMode.HYBRID : mode, k, weight, max);
    }

    public SearchResult search(Query query) {
        long start = System.nanoTime();
        Retrieval retrieval = retrieve(query.text(), query.projectIds(), query.mode(),
                candidates(query.mode(), query.questionWeight(), query.limit()), query.questionWeight(),
                query.maxQuestions());
        List<Rrf.Fused> ranked = rank(query.mode(), retrieval, query.limit(), props.rrfK(), query.questionWeight());
        Map<UUID, ChunkDetail> details = repository.details(ranked.stream().map(Rrf.Fused::chunkId).toList());
        return new SearchResult(query.text(), query.mode(), query.limit(), query.questionWeight(), query.maxQuestions(),
                retrieval.space() == null ? null : SpaceInfo.of(retrieval.space()), retrieval.instructions(),
                retrieval.codes(), hits(ranked, details, matchedQuestions(retrieval)),
                (System.nanoTime() - start) / 1_000_000);
    }

    /**
     * Candidate chunks per retrieval: fusion needs more than the result size, a single list does
     * not. VECTOR fuses when questions are searched.
     */
    int candidates(SearchMode mode, double questionWeight, int limit) {
        boolean fused = mode == SearchMode.HYBRID || mode == SearchMode.VECTOR && questionWeight > 0;
        return fused ? limit * props.candidates() : limit;
    }

    /** Runs the retrievals the mode needs; questions only when {@code questionWeight} is above 0. */
    Retrieval retrieve(String text, List<UUID> projects, SearchMode mode, int candidates, double questionWeight,
                       int maxQuestions) {
        return retrieveAll(text, projects, mode, candidates, questionWeight > 0 ? Set.of(maxQuestions) : Set.of())
                .forMax(maxQuestions);
    }

    /**
     * Runs the retrievals the mode needs, with one question query per count in
     * {@code questionCounts} (none when it is empty). The evaluation passes HYBRID to get every
     * list once and scores all modes and settings from them.
     */
    Retrievals retrieveAll(String text, List<UUID> projects, SearchMode mode, int candidates,
                           Collection<Integer> questionCounts) {
        List<String> codes = QueryCodes.of(text);
        if (mode == SearchMode.KEYWORD) {
            return new Retrievals(new Retrieval(null, List.of(), codes, List.of(), List.of(),
                    repository.keyword(text, codes, projects, candidates)), Map.of());
        }
        // Checked before any query, so a search that cannot embed fails without work.
        EmbeddingSpace space = servedActiveSpace();
        List<Ranked> keyword = mode == SearchMode.VECTOR ? List.of()
                : repository.keyword(text, codes, projects, candidates);
        Map<String, List<UUID>> byInstruction = new LinkedHashMap<>();
        List<ProjectInstruction> used = new ArrayList<>();
        for (UUID project : projects) {
            var own = instructions.current(project);
            String instruction = own.map(ProjectQueryInstructionRepository.InstructionRow::instruction)
                    .orElse(embeddingProps.defaultQueryInstruction());
            byInstruction.computeIfAbsent(instruction, i -> new ArrayList<>()).add(project);
            used.add(new ProjectInstruction(project, QuerySpec.instructionSha256(instruction), own.isEmpty()));
        }
        int questionRows = candidates * props.questionOverfetch();
        Set<Integer> counts = new TreeSet<>(questionCounts);
        List<Ranked> content = new ArrayList<>();
        Map<Integer, List<QuestionHit>> questions = new LinkedHashMap<>();
        counts.forEach(n -> questions.put(n, new ArrayList<>()));
        byInstruction.forEach((instruction, group) -> {
            float[] q = embeddings.embedQuery(space.querySpec(instruction), text);
            content.addAll(repository.content(space, q, group, candidates));
            for (int n : counts) {
                questions.get(n).addAll(repository.questions(space, q, group, candidates, questionRows, n));
            }
        });
        Map<Integer, List<QuestionHit>> merged = new LinkedHashMap<>();
        questions.forEach((n, rows) -> merged.put(n,
                closest(rows, QuestionHit::chunkId, QuestionHit::distance, candidates)));
        Retrieval base = new Retrieval(space, List.copyOf(used), codes,
                closest(content, Ranked::chunkId, Ranked::score, candidates), List.of(), keyword);
        return new Retrievals(base, merged);
    }

    /**
     * Merges the lists of the instruction groups by distance. Groups cover disjoint projects, so a
     * chunk appears once; the de-duplication only guards the merge.
     */
    static <T> List<T> closest(List<T> rows, Function<T, UUID> id, Function<T, Double> distance, int limit) {
        List<T> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparing(distance));
        Set<UUID> seen = new LinkedHashSet<>();
        return sorted.stream().filter(r -> seen.add(id.apply(r))).limit(limit).toList();
    }

    /**
     * Ranks for a mode from a retrieval; scores are the mode's own (see {@link SearchHit#score()}).
     * VECTOR is content distance alone when questions are not fused (weight 0, or none found, as in
     * a project without questions), so its score keeps one meaning per result list.
     */
    static List<Rrf.Fused> rank(SearchMode mode, Retrieval retrieval, int limit, int rrfK, double questionWeight) {
        List<UUID> content = retrieval.content().stream().map(Ranked::chunkId).toList();
        List<UUID> questions = questionWeight > 0
                ? retrieval.questions().stream().map(QuestionHit::chunkId).toList() : List.of();
        Rrf.Weights weights = Rrf.Weights.withQuestions(questionWeight);
        return switch (mode) {
            case VECTOR -> questions.isEmpty() ? single(retrieval.content(), limit, true)
                    : Rrf.fuse(content, questions, List.of(), weights, rrfK, limit);
            case KEYWORD -> single(retrieval.keyword(), limit, false);
            case HYBRID -> Rrf.fuse(content, questions, retrieval.keyword().stream().map(Ranked::chunkId).toList(),
                    weights, rrfK, limit);
        };
    }

    private static List<Rrf.Fused> single(List<Ranked> list, int limit, boolean content) {
        List<Rrf.Fused> out = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, list.size()); i++) {
            Ranked r = list.get(i);
            out.add(new Rrf.Fused(r.chunkId(), r.score(), content ? i + 1 : 0, 0, content ? 0 : i + 1));
        }
        return out;
    }

    /** Each chunk of the question list with the text of its closest question. */
    static Map<UUID, String> matchedQuestions(Retrieval retrieval) {
        Map<UUID, String> matched = new HashMap<>();
        for (QuestionHit q : retrieval.questions()) {
            if (q.question() != null) {
                matched.putIfAbsent(q.chunkId(), q.question());
            }
        }
        return matched;
    }

    int rrfK() {
        return props.rrfK();
    }

    private EmbeddingSpace servedActiveSpace() {
        EmbeddingSpace active = spaces.activeSpace().orElseThrow(SearchException.NoActiveSpace::new);
        if (!active.fingerprint().equals(spaces.configuredSpec().fingerprint())) {
            throw new SearchException.SpaceNotServed(active);
        }
        return active;
    }

    /** The question is shown only where the question list ranked the chunk in this result. */
    static List<SearchHit> hits(List<Rrf.Fused> ranked, Map<UUID, ChunkDetail> details, Map<UUID, String> matched) {
        List<SearchHit> hits = new ArrayList<>(ranked.size());
        for (Rrf.Fused f : ranked) {
            ChunkDetail d = details.get(f.chunkId());
            if (d == null) {
                continue; // replaced by a newer run between retrieval and details
            }
            hits.add(new SearchHit(hits.size() + 1, f.score(), f.contentRank(), f.questionRank(), f.keywordRank(),
                    f.questionRank() > 0 ? matched.get(f.chunkId()) : null, d.chunkId(), d.documentId(), d.document(),
                    d.projectId(), d.ordinal(), d.kind(), d.sectionPath(), d.pageLabels(), d.header(), d.text()));
        }
        return hits;
    }
}