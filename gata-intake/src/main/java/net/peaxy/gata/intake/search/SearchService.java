package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.rerank.RerankPassage;
import net.peaxy.gata.core.rerank.Reranking;
import net.peaxy.gata.core.rerank.Reranking.Reranked;
import net.peaxy.gata.core.search.*;
import net.peaxy.gata.intake.baseline.BaselineLevel;
import net.peaxy.gata.intake.embedding.EmbeddingProperties;
import net.peaxy.gata.intake.embedding.EmbeddingService;
import net.peaxy.gata.core.embedding.QuerySpec;
import net.peaxy.gata.intake.embedding.instruction.ProjectQueryInstructionRepository;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import net.peaxy.gata.intake.rerank.RerankService;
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
import java.util.Optional;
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
 * <b>Facets.</b> A query that names equipment is also searched within the documents that cover it
 * ({@link SearchFacets}), and those lists are fused with weight {@code facetWeight}. Weight 0, or a query
 * that names none, gives exactly the search without facets.
 * <p>
 * <b>Glossary.</b> Keyword search can match an abbreviation the documents define and its long form as one
 * ({@link SearchGlossary}).
 * <p>
 * <b>Duplicates.</b> Passages with the same text can be shown once ({@link Duplicates}), before reranking and
 * the cut to the result size. A copy from the documents the query names is shown rather than another.
 * <p>
 * <b>Reranking.</b> With a reranker, the first fused candidates are reordered by how well each passage
 * answers the query ({@link RerankService}). When it does not answer, the result keeps the fused order
 * and says so.
 * <p>
 * <b>Images.</b> Each hit carries the images that come with its chunk (gata_chunk_images), read
 * once for the final hits: the view the release export reads, so a search here shows the pictures
 * GATA-CHAT will show.
 * <p>
 * <b>Corpus.</b> A search that names a baseline ({@link Corpus}) reads that index instead, through
 * {@link BaselineSearch}: the same query vectors and the same ranking, without
 * questions, images, facets, glossary, merging and reranking.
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
     * @param facetWeight    weight of the lists within the documents the query names; 0 uses no facets
     * @param rerank         whether the reranker orders the first candidates
     * @param glossary       whether keyword search matches abbreviations and their long forms as one
     * @param mergeDuplicates whether passages with the same text are shown once
     */
    public record Query(String text, List<UUID> projectIds, SearchMode mode, int limit, double questionWeight,
                        int maxQuestions, double facetWeight, boolean rerank, boolean glossary,
                        boolean mergeDuplicates) {

        /** A search with none of {@link Options}. */
        Query(String text, List<UUID> projectIds, SearchMode mode, int limit, double questionWeight, int maxQuestions) {
            this(text, projectIds, mode, limit, questionWeight, maxQuestions, 0, false, false, false);
        }
    }

    /** What a request says about the parts of a search that can be switched; null takes the configured value. */
    public record Options(@Nullable Double facetWeight, @Nullable Boolean rerank, @Nullable Boolean glossary,
                          @Nullable Boolean mergeDuplicates) {

        public static final Options OFF = new Options(0.0, false, false, false);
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
     * @param facetWeight    0 for a baseline, which has no facets
     * @param facets         the equipment the query names and the documents searched for it; empty at weight 0
     * @param reranked       whether the reranker ordered the hits; false when it was not asked or did not
     *                       answer
     * @param terms          the abbreviations of the query that keyword search matched in both forms
     */
    public record SearchResult(String query, SearchMode mode, int limit, double questionWeight, int maxQuestions,
                               @Nullable SpaceInfo space, List<ProjectInstruction> instructions, List<String> codes,
                               List<SearchHit> hits, long tookMs, Corpus corpus, List<BaselineSearch.Gap> baselineGaps,
                               double facetWeight, SearchFacets.Scope facets, boolean reranked,
                               List<Glossary.Match> terms) {
    }

    /** The candidate lists of one query; a list is empty when its retrieval did not run. */
    record Retrieval(@Nullable EmbeddingSpace space, List<ProjectInstruction> instructions, List<String> codes,
                     List<Ranked> content, List<QuestionHit> questions, List<Ranked> keyword) {

        Retrieval withQuestions(List<QuestionHit> list) {
            return new Retrieval(space, instructions, codes, content, list, keyword);
        }

        Retrieval withKeyword(List<Ranked> list) {
            return new Retrieval(space, instructions, codes, content, questions, list);
        }

        Ranking.Lists lists() {
            return new Ranking.Lists(content, questions.stream().map(QuestionHit::chunkId).toList(), keyword);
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
    private final SearchFacets facets;
    private final RerankService reranker;
    private final SearchGlossary glossary;

    public SearchService(ChunkSearchRepository repository, BaselineSearch baselines, EmbeddingSpaceService spaces,
                         EmbeddingService embeddings, EmbeddingProperties embeddingProps,
                         ProjectQueryInstructionRepository instructions, SearchProperties props, SearchFacets facets,
                         RerankService reranker, SearchGlossary glossary) {
        this.repository = repository;
        this.baselines = baselines;
        this.spaces = spaces;
        this.embeddings = embeddings;
        this.embeddingProps = embeddingProps;
        this.instructions = instructions;
        this.props = props;
        this.facets = facets;
        this.reranker = reranker;
        this.glossary = glossary;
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

    /** Rejects a facet weight outside 0 to 2 (NaN included); shared with the evaluation grid. */
    static double checkFacetWeight(double weight) {
        if (!(weight >= 0 && weight <= 2)) {
            throw new SearchException.Invalid("facetWeight must be between 0 and 2");
        }
        return weight;
    }

    /** As the method below, with none of the options: an evaluation sets them itself. */
    public Query query(@Nullable String text, @Nullable List<UUID> projectIds, @Nullable SearchMode mode,
                       @Nullable Integer limit, @Nullable Double questionWeight, @Nullable Integer maxQuestions) {
        return query(text, projectIds, mode, limit, questionWeight, maxQuestions, Options.OFF);
    }

    /**
     * Fills defaults and validates: text present, projects present and not deleted, limit in
     * range, question weight 0 to 1, maxQuestions 1 to 20, facet weight 0 to 2, and a reranker configured
     * when one is asked for.
     */
    public Query query(@Nullable String text, @Nullable List<UUID> projectIds, @Nullable SearchMode mode,
                       @Nullable Integer limit, @Nullable Double questionWeight, @Nullable Integer maxQuestions,
                       Options options) {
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
        double facet = checkFacetWeight(options.facetWeight() == null ? props.facetWeight() : options.facetWeight());
        if (Boolean.TRUE.equals(options.rerank())) {
            requireReranker();
        }
        return new Query(text.strip(), projects, mode == null ? SearchMode.HYBRID : mode, k, weight, max, facet,
                options.rerank() == null ? reranker.enabled() : options.rerank(),
                options.glossary() == null ? props.glossary() : options.glossary(),
                options.mergeDuplicates() == null ? props.mergeDuplicates() : options.mergeDuplicates());
    }

    /** Searches the live index. */
    public SearchResult search(Query query) {
        long start = System.nanoTime();
        SearchFacets.@Nullable Known known = query.facetWeight() > 0 || query.rerank()
                ? facets.known(query.projectIds()) : null;
        SearchFacets.Scope scope = query.facetWeight() > 0 ? known.scope(query.text()) : SearchFacets.Scope.NONE;
        // A reranker can only raise what it is given, so the lists then reach at least as deep as it reads.
        int depth = query.rerank() ? Math.max(query.limit(), reranker.candidates()) : query.limit();
        int candidates = scope.isEmpty() ? candidates(query.mode(), query.questionWeight(), query.limit())
                : query.limit() * props.candidates();
        candidates = query.rerank() ? Math.max(candidates, reranker.candidates()) : candidates;
        Set<Integer> counts = query.questionWeight() > 0 ? Set.of(query.maxQuestions()) : Set.of();
        List<Glossary.Term> terms = query.glossary() && query.mode() != SearchMode.VECTOR
                ? glossary.terms(query.projectIds()) : List.of();
        Retrievals retrievals = retrieveAll(query.text(), query.projectIds(), query.mode(), candidates, counts, null,
                terms);
        Retrieval retrieval = retrievals.forMax(query.maxQuestions());
        Retrieval scoped = scope.isEmpty() ? null : retrieveWithin(query.text(), query.projectIds(), query.mode(),
                candidates, counts, null, retrievals.query(), scope.documents(), terms).forMax(query.maxQuestions());

        // Copies are only known with the text, so merging reads every candidate and fills freed places from them.
        List<Rrf.Fused> candidateList = rank(query.mode(), retrieval, scoped,
                query.mergeDuplicates() ? Integer.MAX_VALUE : depth, props.rrfK(), query.questionWeight(),
                query.facetWeight());
        Map<UUID, ChunkDetail> details = repository.details(candidateList.stream().map(Rrf.Fused::chunkId).toList());
        Map<UUID, List<Rrf.Fused>> copies = new HashMap<>();
        List<Rrf.Fused> fused = query.mergeDuplicates()
                ? merge(candidateList, details, scope.documents(), copies).stream().limit(depth).toList() : candidateList;
        Optional<List<Reranked<Rrf.Fused>>> reranked = query.rerank()
                ? rerank(query.text(), fused, details, known) : Optional.empty();
        List<Reranked<Rrf.Fused>> ranked = reranked.orElseGet(() -> unranked(fused)).stream()
                .limit(query.limit()).toList();
        Map<UUID, List<ChunkImage>> images = repository.images(ranked.stream().map(r -> r.item().chunkId())
                .filter(details::containsKey).toList());
        return new SearchResult(query.text(), query.mode(), query.limit(), query.questionWeight(), query.maxQuestions(),
                retrieval.space() == null ? null : SpaceInfo.of(retrieval.space()), retrieval.instructions(),
                retrieval.codes(), rerankedHits(ranked, details, matchedQuestions(retrieval, scoped), images, copies),
                (System.nanoTime() - start) / 1_000_000, Corpus.ENRICHED, List.of(), query.facetWeight(), scope,
                reranked.isPresent(), matches(query.text(), terms));
    }

    /**
     * The candidates with each text once.
     *
     * @param scope  the documents the query names, whose copy is shown rather than another
     * @param copies receives, by the id of the copy shown, the others
     */
    static List<Rrf.Fused> merge(List<Rrf.Fused> ranked, Map<UUID, ChunkDetail> details, Set<UUID> scope,
                                 Map<UUID, List<Rrf.Fused>> copies) {
        List<Rrf.Fused> present = ranked.stream().filter(f -> details.containsKey(f.chunkId())).toList();
        List<Rrf.Fused> merged = new ArrayList<>();
        for (Duplicates.Merged<Rrf.Fused> m : Duplicates.merge(present, f -> details.get(f.chunkId()).text(),
                f -> scope.contains(details.get(f.chunkId()).documentId()))) {
            merged.add(m.item());
            if (!m.others().isEmpty()) {
                copies.put(m.item().chunkId(), m.others());
            }
        }
        return merged;
    }

    /** The terms keyword search finds in the query. */
    static List<Glossary.Match> matches(String text, List<Glossary.Term> terms) {
        return Glossary.expand(KeywordSearch.of(text).words(), terms).matches();
    }

    /** The candidates in the reranker's order; empty when it gives no scores. */
    private Optional<List<Reranked<Rrf.Fused>>> rerank(String text, List<Rrf.Fused> fused,
                                                       Map<UUID, ChunkDetail> details, SearchFacets.Known known) {
        List<Rrf.Fused> present = fused.stream().filter(f -> details.containsKey(f.chunkId())).toList();
        List<String> passages = present.stream().limit(reranker.candidates())
                .map(f -> passage(details.get(f.chunkId()), known)).toList();
        return reranker.scoreForSearch(text, passages)
                .map(scores -> Reranking.order(present, scores, reranker.candidates()));
    }

    /** What the reranker reads of a chunk; the same text in a search and in an evaluation. */
    static String passage(ChunkDetail chunk, SearchFacets.Known known) {
        return RerankPassage.of(known.of(chunk.documentId()), chunk.header(), chunk.text());
    }

    private static List<Reranked<Rrf.Fused>> unranked(List<Rrf.Fused> fused) {
        List<Reranked<Rrf.Fused>> out = new ArrayList<>(fused.size());
        for (Rrf.Fused f : fused) {
            out.add(new Reranked<>(f, null, out.size() + 1));
        }
        return out;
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
                hits(ranked, details, Map.of(), Map.of()), (System.nanoTime() - start) / 1_000_000, corpus, gaps, 0,
                SearchFacets.Scope.NONE, false, List.of());
    }

    /**
     * Candidate chunks per retrieval: fusion needs more than the result size, a single list does
     * not. VECTOR fuses when questions are searched.
     */
    int candidates(SearchMode mode, double questionWeight, int limit) {
        boolean fused = mode == SearchMode.HYBRID || mode == SearchMode.VECTOR && questionWeight > 0;
        return fused ? limit * props.candidates() : limit;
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
        return retrieveAll(text, projects, mode, candidates, questionCounts, excludeSha256, List.of());
    }

    /** As the method above, with the abbreviations of {@code terms} matched in both forms by keyword search. */
    Retrievals retrieveAll(String text, List<UUID> projects, SearchMode mode, int candidates,
                           Collection<Integer> questionCounts, @Nullable String excludeSha256,
                           List<Glossary.Term> terms) {
        List<String> codes = QueryCodes.of(text);
        if (mode == SearchMode.KEYWORD) {
            return new Retrievals(new Retrieval(null, List.of(), codes, List.of(), List.of(),
                    keyword(text, codes, projects, null, candidates, terms)), Map.of());
        }
        // Checked before any query, so a search that cannot embed fails without work.
        EmbeddingSpace space = servedActiveSpace();
        List<Ranked> keyword = mode == SearchMode.VECTOR ? List.of()
                : keyword(text, codes, projects, null, candidates, terms);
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
     * The lists of {@link #retrieveAll}, read within the documents a query names.
     *
     * @param query     the vectors those lists were read with; null for KEYWORD, which embeds nothing
     * @param documents not empty
     */
    Retrievals retrieveWithin(String text, List<UUID> projects, SearchMode mode, int candidates,
                              Collection<Integer> questionCounts, @Nullable String excludeSha256,
                              @Nullable QueryVectors query, Set<UUID> documents, List<Glossary.Term> terms) {
        List<String> codes = QueryCodes.of(text);
        List<Ranked> keyword = mode == SearchMode.VECTOR ? List.of()
                : keyword(text, codes, projects, documents, candidates, terms);
        List<Ranked> content = new ArrayList<>();
        Map<Integer, List<QuestionHit>> questions = new LinkedHashMap<>();
        if (query != null) {
            for (QueryVector q : query.vectors()) {
                content.addAll(repository.contentWithin(query.space(), q.vector(), q.projects(), documents, candidates));
                for (int n : new TreeSet<>(questionCounts)) {
                    questions.computeIfAbsent(n, key -> new ArrayList<>()).addAll(repository.questionsWithin(
                            query.space(), q.vector(), q.projects(), documents, candidates, n, excludeSha256));
                }
            }
        }
        questions.replaceAll((n, rows) ->
                Ranking.closest(rows, QuestionHit::chunkId, QuestionHit::distance, candidates));
        return new Retrievals(new Retrieval(query == null ? null : query.space(), List.of(), codes,
                Ranking.closest(content, Ranked::chunkId, Ranked::score, candidates), List.of(), keyword),
                questions, query);
    }

    /** Keyword search over all documents, or within some; with terms, abbreviations match in both forms. */
    List<Ranked> keyword(String text, List<String> codes, List<UUID> projects, @Nullable Set<UUID> documents,
                         int candidates, List<Glossary.Term> terms) {
        if (!terms.isEmpty()) {
            return repository.keywordWithTerms(text, codes, projects, documents, candidates, terms);
        }
        return documents == null ? repository.keyword(text, codes, projects, candidates)
                : repository.keywordWithin(text, codes, projects, documents, candidates);
    }

    /** The projects' abbreviations; an evaluation reads them once. */
    List<Glossary.Term> terms(List<UUID> projects) {
        return glossary.terms(projects);
    }

    RerankService reranker() {
        return reranker;
    }

    /** What the documents of the projects cover; an evaluation reads it once. */
    SearchFacets.Known knownFacets(List<UUID> projects) {
        return facets.known(projects);
    }

    /** Rejects a request for a reranker that is not configured. */
    void requireReranker() {
        if (!reranker.enabled()) {
            throw new SearchException.Invalid("Reranking is switched off; set RERANK_ENABLED and RERANK_URL");
        }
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

    /** The same with the lists read within the documents the query names; null when it names none. */
    static List<Rrf.Fused> rank(SearchMode mode, Retrieval retrieval, @Nullable Retrieval scoped, int limit, int rrfK,
                                double questionWeight, double facetWeight) {
        return Ranking.rank(mode, retrieval.lists(), scoped == null ? Ranking.Lists.NONE : scoped.lists(), limit, rrfK,
                questionWeight, facetWeight);
    }

    /** Matched questions of both retrievals: a chunk can be found through a question in the scope alone. */
    static Map<UUID, String> matchedQuestions(Retrieval retrieval, @Nullable Retrieval scoped) {
        Map<UUID, String> matched = matchedQuestions(retrieval);
        if (scoped != null) {
            matchedQuestions(scoped).forEach(matched::putIfAbsent);
        }
        return matched;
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
        return rerankedHits(unranked(ranked), details, matched, images, Map.of());
    }

    static List<SearchHit> rerankedHits(List<Reranked<Rrf.Fused>> ranked, Map<UUID, ChunkDetail> details,
                                        Map<UUID, String> matched, Map<UUID, List<ChunkImage>> images,
                                        Map<UUID, List<Rrf.Fused>> copies) {
        List<SearchHit> hits = new ArrayList<>(ranked.size());
        for (Reranked<Rrf.Fused> r : ranked) {
            Rrf.Fused f = r.item();
            ChunkDetail d = details.get(f.chunkId());
            if (d == null) {
                continue; // replaced by a newer run between retrieval and details
            }
            hits.add(new SearchHit(hits.size() + 1, r.fusedRank(), r.score(), f.score(), f.contentRank(),
                    f.questionRank(), f.keywordRank(), f.scoped(), byQuestion(f) ? matched.get(f.chunkId()) : null,
                    d.chunkId(), d.documentId(), d.document(), d.projectId(), d.ordinal(), d.kind(), d.sectionPath(),
                    d.pageLabels(), d.header(), d.text(), images.getOrDefault(d.chunkId(), List.of()),
                    copies.getOrDefault(d.chunkId(), List.of()).stream().map(c -> copy(details.get(c.chunkId()))).toList()));
        }
        return hits;
    }

    private static SearchHit.Copy copy(ChunkDetail c) {
        return new SearchHit.Copy(c.chunkId(), c.documentId(), c.document(), c.sectionPath(), c.pageLabels());
    }

    /** Whether a question list ranked the chunk. */
    static boolean byQuestion(Rrf.Fused f) {
        return f.questionRank() > 0 || f.scoped().question() > 0;
    }
}
