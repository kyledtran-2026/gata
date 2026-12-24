package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.*;
import net.peaxy.gata.intake.baseline.BaselineLevel;
import net.peaxy.gata.intake.embedding.EmbeddingProperties;
import net.peaxy.gata.intake.embedding.EmbeddingService;
import net.peaxy.gata.core.embedding.QuerySpec;
import net.peaxy.gata.intake.embedding.instruction.ProjectQueryInstructionRepository;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import net.peaxy.gata.intake.search.ChunkSearchRepository.ChunkDetail;
import net.peaxy.gata.intake.search.ChunkSearchRepository.QuestionHit;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Searches active chunks of one or more projects through three retrievals: the chunks' content
 * vectors, the vectors of the questions step 600 wrote for them, and keywords.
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
 * <p>
 * <b>Images.</b> Each hit carries the images that come with its chunk (gata_chunk_images), read
 * once for the final hits: the view the release export reads, so a search here shows the pictures
 * GATA-CHAT will show.
 * <p>
 * <b>Corpus.</b> A search that names a baseline ({@link Corpus}) reads that index instead, through
 * {@link BaselineSearch}: the same query vectors and the same ranking, without questions and images.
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

    /**
     * @param questionWeight 0 for a baseline, which has no questions; so is {@code maxQuestions}
     * @param corpus         the index searched
     * @param baselineGaps   documents whose baseline is missing or out of date; empty for the live index
     */
    public record SearchResult(String query, SearchMode mode, int limit, double questionWeight, int maxQuestions,
                               @Nullable SpaceInfo space, List<ProjectInstruction> instructions, List<String> codes,
                               List<SearchHit> hits, long tookMs, Corpus corpus, List<BaselineSearch.Gap> baselineGaps) {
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
     * @param query     the vectors the lists were read with, to read a baseline with the same ones; null
     *                  when nothing was embedded
     */
    record Retrievals(Retrieval base, Map<Integer, List<QuestionHit>> questions, @Nullable QueryVectors query) {

        Retrievals {
            questions = Map.copyOf(questions);
        }

        /** Lists read without a vector. */
        Retrievals(Retrieval base, Map<Integer, List<QuestionHit>> questions) {
            this(base, questions, null);
        }

        /** The retrieval with the question list of this count; empty when it was not searched. */
        Retrieval forMax(int maxQuestions) {
            return base.withQuestions(questions.getOrDefault(maxQuestions, List.of()));
        }
    }

    /** A query embedded with one instruction, for the projects that have it. */
    record QueryVector(float[] vector, List<UUID> projects) {
    }

    /** A query embedded for its projects, one vector per distinct instruction. Serves every corpus. */
    record QueryVectors(EmbeddingSpace space, List<ProjectInstruction> instructions, List<QueryVector> vectors) {
    }

    private final ChunkSearchRepository repository;
    private final BaselineSearch baselines;
    private final EmbeddingSpaceService spaces;
    private final EmbeddingService embeddings;
    private final EmbeddingProperties embeddingProps;
    private final ProjectQueryInstructionRepository instructions;
    private final SearchProperties props;

    public SearchService(ChunkSearchRepository repository, BaselineSearch baselines, EmbeddingSpaceService spaces,
                         EmbeddingService embeddings, EmbeddingProperties embeddingProps,
                         ProjectQueryInstructionRepository instructions, SearchProperties props) {
        this.repository = repository;
        this.baselines = baselines;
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

    /** Searches the live index. */
    public SearchResult search(Query query) {
        long start = System.nanoTime();
        Retrieval retrieval = retrieve(query.text(), query.projectIds(), query.mode(),
                candidates(query.mode(), query.questionWeight(), query.limit()), query.questionWeight(),
                query.maxQuestions());
        List<Rrf.Fused> ranked = rank(query.mode(), retrieval, query.limit(), props.rrfK(), query.questionWeight());
        Map<UUID, ChunkDetail> details = repository.details(ranked.stream().map(Rrf.Fused::chunkId).toList());
        Map<UUID, List<ChunkImage>> images = repository.images(details.keySet());
        return new SearchResult(query.text(), query.mode(), query.limit(), query.questionWeight(), query.maxQuestions(),
                retrieval.space() == null ? null : SpaceInfo.of(retrieval.space()), retrieval.instructions(),
                retrieval.codes(), hits(ranked, details, matchedQuestions(retrieval), images),
                (System.nanoTime() - start) / 1_000_000, Corpus.ENRICHED, List.of());
    }

    /**
     * Searches the named index; null is the live one. A baseline has no questions, so the query's
     * question settings do not apply to it: its result is what a question weight of 0 gives.
     *
     * @throws SearchException.NotBuilt when a project has nothing of the baseline to search
     */
    public SearchResult search(Query query, @Nullable Corpus corpus) {
        BaselineLevel level = corpus == null ? null : corpus.level();
        if (level == null) {
            return search(query);
        }
        long start = System.nanoTime();
        // Both checks before the query is embedded, so a search that cannot run fails without work.
        EmbeddingSpace space = query.mode() == SearchMode.KEYWORD ? null : servedActiveSpace();
        List<BaselineSearch.Gap> gaps = baselines.gaps(query.projectIds(), level, query.mode());
        Retrieval retrieval = baselines.retrieve(query.text(), query.projectIds(), query.mode(),
                candidates(query.mode(), 0, query.limit()), level,
                space == null ? null : embed(space, query.text(), query.projectIds()));
        List<Rrf.Fused> ranked = rank(query.mode(), retrieval, query.limit(), props.rrfK(), 0);
        Map<UUID, ChunkDetail> details = baselines.details(ranked.stream().map(Rrf.Fused::chunkId).toList());
        return new SearchResult(query.text(), query.mode(), query.limit(), 0, 0,
                space == null ? null : SpaceInfo.of(space), retrieval.instructions(), retrieval.codes(),
                hits(ranked, details, Map.of(), Map.of()), (System.nanoTime() - start) / 1_000_000, corpus, gaps);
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
        return retrieveAll(text, projects, mode, candidates, questionCounts, null);
    }

    /**
     * As {@link #retrieveAll(String, List, SearchMode, int, Collection)}; with {@code excludeSha256},
     * every question list leaves out stored questions whose text has that hash (the evaluation's
     * holdout, {@link ChunkSearchRepository#questions(EmbeddingSpace, float[], Collection, int, int, int, String)}).
     * Content and keyword lists are the same either way.
     */
    Retrievals retrieveAll(String text, List<UUID> projects, SearchMode mode, int candidates,
                           Collection<Integer> questionCounts, @Nullable String excludeSha256) {
        List<String> codes = QueryCodes.of(text);
        if (mode == SearchMode.KEYWORD) {
            return new Retrievals(new Retrieval(null, List.of(), codes, List.of(), List.of(),
                    repository.keyword(text, codes, projects, candidates)), Map.of());
        }
        // Checked before any query, so a search that cannot embed fails without work.
        EmbeddingSpace space = servedActiveSpace();
        List<Ranked> keyword = mode == SearchMode.VECTOR ? List.of()
                : repository.keyword(text, codes, projects, candidates);
        QueryVectors query = embed(space, text, projects);
        int questionRows = candidates * props.questionOverfetch();
        Set<Integer> counts = new TreeSet<>(questionCounts);
        List<Ranked> content = new ArrayList<>();
        Map<Integer, List<QuestionHit>> questions = new LinkedHashMap<>();
        counts.forEach(n -> questions.put(n, new ArrayList<>()));
        for (QueryVector q : query.vectors()) {
            content.addAll(repository.content(space, q.vector(), q.projects(), candidates));
            for (int n : counts) {
                questions.get(n).addAll(repository.questions(space, q.vector(), q.projects(), candidates, questionRows, n,
                        excludeSha256));
            }
        }
        Map<Integer, List<QuestionHit>> merged = new LinkedHashMap<>();
        questions.forEach((n, rows) -> merged.put(n,
                Ranking.closest(rows, QuestionHit::chunkId, QuestionHit::distance, candidates)));
        Retrieval base = new Retrieval(space, query.instructions(), codes,
                Ranking.closest(content, Ranked::chunkId, Ranked::score, candidates), List.of(), keyword);
        return new Retrievals(base, merged, query);
    }

    /**
     * Each level's documents without a current baseline, in the order of {@code levels}. Checks what
     * {@link #retrieveBaseline} needs, so an evaluation that cannot run fails before its first question.
     *
     * @throws SearchException.NotBuilt when a project has nothing of a level to search
     */
    Map<BaselineLevel, List<BaselineSearch.Gap>> baselineGaps(List<UUID> projects, Collection<BaselineLevel> levels,
                                                              SearchMode mode) {
        if (mode != SearchMode.KEYWORD) {
            servedActiveSpace();
        }
        Map<BaselineLevel, List<BaselineSearch.Gap>> gaps = new LinkedHashMap<>();
        levels.forEach(level -> gaps.put(level, baselines.gaps(projects, level, mode)));
        return gaps;
    }

    /** A baseline's lists for a query already embedded: {@code query} is {@link Retrievals#query()}. */
    Retrieval retrieveBaseline(String text, List<UUID> projects, SearchMode mode, int candidates, BaselineLevel level,
                               @Nullable QueryVectors query) {
        return baselines.retrieve(text, projects, mode, candidates, level, query);
    }

    /** Details of baseline chunks, of any level; ids of the live index are absent. */
    Map<UUID, ChunkDetail> baselineDetails(Collection<UUID> chunkIds) {
        return baselines.details(chunkIds);
    }

    /** Embeds the query once per distinct instruction among the projects. */
    QueryVectors embed(EmbeddingSpace space, String text, List<UUID> projects) {
        Map<String, List<UUID>> byInstruction = new LinkedHashMap<>();
        List<ProjectInstruction> used = new ArrayList<>();
        for (UUID project : projects) {
            var own = instructions.current(project);
            String instruction = own.map(ProjectQueryInstructionRepository.InstructionRow::instruction)
                    .orElseGet(() -> embeddingProps.defaultQueryInstruction());
            byInstruction.computeIfAbsent(instruction, i -> new ArrayList<>()).add(project);
            used.add(new ProjectInstruction(project, QuerySpec.instructionSha256(instruction), own.isEmpty()));
        }
        List<QueryVector> vectors = new ArrayList<>();
        byInstruction.forEach((instruction, group) -> vectors.add(
                new QueryVector(embeddings.embedQuery(space.querySpec(instruction), text), List.copyOf(group))));
        return new QueryVectors(space, List.copyOf(used), List.copyOf(vectors));
    }

    /** Ranks one retrieval for a mode; see {@link Ranking#rank} for what the scores mean. */
    static List<Rrf.Fused> rank(SearchMode mode, Retrieval retrieval, int limit, int rrfK, double questionWeight) {
        return Ranking.rank(mode, retrieval.content(),
                retrieval.questions().stream().map(QuestionHit::chunkId).toList(),
                retrieval.keyword(), limit, rrfK, questionWeight);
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

    /**
     * The question is shown only where the question list ranked the chunk in this result. A chunk
     * without images gets an empty list, so clients never need a null check.
     */
    static List<SearchHit> hits(List<Rrf.Fused> ranked, Map<UUID, ChunkDetail> details, Map<UUID, String> matched,
                                Map<UUID, List<ChunkImage>> images) {
        List<SearchHit> hits = new ArrayList<>(ranked.size());
        for (Rrf.Fused f : ranked) {
            ChunkDetail d = details.get(f.chunkId());
            if (d == null) {
                continue; // replaced by a newer run between retrieval and details
            }
            hits.add(new SearchHit(hits.size() + 1, f.score(), f.contentRank(), f.questionRank(), f.keywordRank(),
                    f.questionRank() > 0 ? matched.get(f.chunkId()) : null, d.chunkId(), d.documentId(), d.document(),
                    d.projectId(), d.ordinal(), d.kind(), d.sectionPath(), d.pageLabels(), d.header(), d.text(),
                    images.getOrDefault(d.chunkId(), List.of())));
        }
        return hits;
    }
}
