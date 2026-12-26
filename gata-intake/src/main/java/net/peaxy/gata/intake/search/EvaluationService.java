package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.Glossary;
import net.peaxy.gata.core.search.QueryCodes;
import net.peaxy.gata.core.search.Ranked;
import net.peaxy.gata.core.search.Rrf;
import net.peaxy.gata.core.search.SearchMode;
import net.peaxy.gata.core.util.Hashes;
import net.peaxy.gata.intake.baseline.BaselineLevel;
import net.peaxy.gata.intake.search.ChunkSearchRepository.ChunkDetail;
import net.peaxy.gata.intake.search.EvaluationSet.Expect;
import net.peaxy.gata.intake.search.EvaluationSet.Question;
import net.peaxy.gata.intake.search.SearchService.ProjectInstruction;
import net.peaxy.gata.intake.search.SearchService.SpaceInfo;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Scores retrieval against a question set: for each question and setting, the rank of the first
 * chunk that answers it, and per setting the hit rate at 1, 3, 5, 10 and k and the mean
 * reciprocal rank.
 * <p>
 * A setting is a mode with a question weight and a question count; the set's modes,
 * {@code questionWeights}, and {@code maxQuestions} form the grid (see {@link #settings}). Each
 * question is retrieved once: the query is embedded once, content and keywords are read once at
 * the hybrid candidate depth, and questions once per count. Every setting is ranked from those
 * lists, so settings are compared on the same candidates.
 * <p>
 * When questions carry groups, the same ranks are also summarized per group (see {@link #groups}),
 * so PDF and authored content are compared on one grid and one retrieval.
 * <p>
 * With {@code excludeOwnQuestion}, each question's question lists leave out stored questions with
 * its exact text ({@link #holdout}); see {@link EvaluationSet}.
 * <p>
 * <b>Baselines.</b> Each level in {@code baselines} adds one setting per mode, read with the same
 * query vectors at the same depth. {@code summary} and {@code groups} stay the live index's, over
 * every question. Indexes are compared in {@code comparableSummary}: every setting over the same
 * questions, graded by the same expectation ({@link #comparable}). Grading the live index by
 * sections there, which SIMPLE does not have, would count an advantage of the grading as one of
 * retrieval.
 * <p>
 * <b>Facets.</b> At a facet weight above 0, a question that names equipment is also retrieved once
 * within the documents that cover it, with the same vectors and holdout. Each question reports what was
 * recognized, so a wrong facet is seen where it does harm.
 * <p>
 * <b>Glossary and duplicates.</b> With the glossary, a question that uses an abbreviation of the projects is
 * searched once more by keyword; each question reports the terms found. With duplicates merged, a result
 * answers when one of its copies does, since a search lists them all.
 * <p>
 * <b>Reranking.</b> At a depth above 0, that many of a setting's first candidates are put in the
 * reranker's order ({@link EvaluationReranking}). Ranks and miss reasons are those of the new order.
 * Baselines have neither facets nor reranking.
 * <p>
 * <b>Misses.</b> A question that is not answered in the first results says why ({@link MissReason}),
 * from two ranks in the setting's whole candidate list, before it is cut to k: the first chunk that
 * answers, and the first chunk of a document that should. {@code misses} counts the reasons, so a
 * change to retrieval is aimed at the step that fails.
 * <p>
 * The report carries what the numbers depend on (space fingerprint, instruction hashes, chunker
 * versions, k, fusion constant, the grid, the holdout, the documents a baseline lacks), so two
 * reports can be compared knowing what changed between them.
 */
@Service
public class EvaluationService {

    static final int DEFAULT_K = 20;
    static final int MAX_QUESTIONS = 1000;
    static final int TOP_SHOWN = 3;
    /** Results in which {@link MissSummary#documentInTop3} looks for an expected document. */
    static final int DOCUMENT_TOP = 3;
    /** Weights and counts per evaluation; each count adds a question query per question. */
    static final int MAX_WEIGHTS = 8;
    static final int MAX_COUNTS = 4;
    /** Facet weights and rerank depths per evaluation. */
    static final int MAX_FACET_WEIGHTS = 4;
    static final int MAX_DEPTHS = 4;
    /** The most candidates a search may rerank (gata.llm.rerank.candidates). */
    static final int MAX_DEPTH = 200;
    /** The group of questions that have none, reported only when other questions have one. */
    static final String UNGROUPED = "(ungrouped)";

    /**
     * One point of the grid.
     *
     * @param name           "HYBRID w0.9 q10 f1 gl md rr20", "VECTOR w0", "KEYWORD", "SIMPLE VECTOR": the key
     *                       of the report's maps. Facets (f), glossary (gl), merged duplicates (md) and
     *                       reranking (rr) are named only when used
     * @param questionWeight 0 when questions are not searched
     * @param maxQuestions   questions per chunk searched; 0 when questions are not searched
     * @param baseline       the baseline searched; null for the live index
     * @param facetWeight    0 when facets are not used
     * @param rerankDepth    candidates the reranker orders; 0 for the fused order
     * @param glossary       whether keyword search matches abbreviations and their long forms as one
     * @param mergeDuplicates whether passages with the same text are shown once
     */
    public record Setting(String name, SearchMode mode, double questionWeight, int maxQuestions,
                          @Nullable BaselineLevel baseline, double facetWeight, int rerankDepth,
                          boolean glossary, boolean mergeDuplicates) {

        static Setting of(SearchMode mode, double weight, int count) {
            if (mode == SearchMode.KEYWORD) {
                return new Setting("KEYWORD", mode, 0, 0, null, 0, 0, false, false);
            }
            if (weight == 0) {
                return new Setting(mode + " w0", mode, 0, 0, null, 0, 0, false, false);
            }
            return new Setting(mode + " w" + plain(weight) + " q" + count, mode, weight, count, null, 0, 0, false, false);
        }

        /**
         * The setting with facets at this weight, the glossary, duplicates merged and the reranker at this
         * depth; 0 and false leave a part out. VECTOR has no keywords, so no glossary either.
         */
        Setting with(double facets, boolean terms, boolean merge, int depth) {
            boolean gl = terms && mode != SearchMode.VECTOR;
            return new Setting(name + (facets == 0 ? "" : " f" + plain(facets)) + (gl ? " gl" : "") + (merge ? " md" : "")
                    + (depth == 0 ? "" : " rr" + depth), mode, questionWeight, maxQuestions, baseline, facets, depth, gl,
                    merge);
        }

        static Setting of(BaselineLevel baseline, SearchMode mode) {
            return new Setting(baseline + " " + mode, mode, 0, 0, baseline, 0, 0, false, false);
        }

        boolean searchesQuestions() {
            return maxQuestions > 0;
        }

        private static String plain(double weight) {
            return BigDecimal.valueOf(weight).stripTrailingZeros().toPlainString();
        }
    }

    /**
     * @param excludeOwnQuestion whether each question's own stored text was left out of its question lists
     * @param baselineGaps       per baseline in the report, the documents it lacks or holds out of date;
     *                           each lowers that baseline's scores for a reason that is not retrieval
     * @param reranker           the reranker and its times; null when no setting uses it
     */
    public record Context(List<UUID> projects, int k, int rrfK, List<Double> questionWeights,
                          List<Integer> maxQuestions, @Nullable SpaceInfo space, List<ProjectInstruction> instructions,
                          List<String> chunkerVersions, boolean excludeOwnQuestion,
                          Map<BaselineLevel, List<BaselineSearch.Gap>> baselineGaps, List<Double> facetWeights,
                          List<Integer> rerankDepths, EvaluationReranking.@Nullable Use reranker, List<Boolean> glossary,
                          List<Boolean> mergeDuplicates) {
    }

    public record SettingSummary(Setting setting, ModeSummary scores) {
    }

    /**
     * Every setting's scores over the questions of one group.
     *
     * @param group     the questions' group, or {@link #UNGROUPED}
     * @param questions how many questions the group has
     * @param summary   one entry per setting, in grid order
     */
    public record GroupSummary(String group, int questions, List<SettingSummary> summary) {
    }

    /**
     * A result as the report shows it: enough to see why it was (not) relevant.
     *
     * @param matchedQuestion the generated question that ranked it, when the question list did
     */
    public record ShownHit(int rank, String document, List<String> pages, String section, String kind,
                           boolean relevant, @Nullable String matchedQuestion) {
    }

    /**
     * @param group          the question's group; null when it has none
     * @param firstRelevant  per setting name, rank of the first relevant chunk; 0 when none in the top k
     * @param comparableRank the same, graded as {@code comparableSummary} grades it; empty when the question
     *                       is not comparable or the report has no baselines
     * @param top            per setting name, the first results
     * @param candidateRank  per setting name, rank of the first relevant chunk among all candidates of the
     *                       setting, graded as {@code firstRelevant}; 0 when none is. A reranker of the
     *                       first n candidates can only answer questions with a rank of 1 to n in the
     *                       same setting without it
     * @param documentRank   per setting name, rank of the first chunk of an expected document among all
     *                       candidates, 0 when none is; empty when the expectation names no document
     * @param missReason     per setting name, why the question is not answered in the first results
     * @param facets         the equipment the question names and the documents searched for it; null when no
     *                       setting uses facets
     * @param terms          the abbreviations of the question that were matched in both forms; null when no
     *                       setting uses the glossary
     */
    public record QuestionReport(String id, String question, @Nullable String group,
                                 Map<String, Integer> firstRelevant, Map<String, Integer> comparableRank,
                                 Map<String, List<ShownHit>> top, Map<String, Integer> candidateRank,
                                 Map<String, Integer> documentRank, Map<String, MissReason> missReason,
                                 SearchFacets.@Nullable Scope facets, @Nullable List<Glossary.Match> terms) {
    }

    /**
     * Why one setting misses questions, over all of them or one group's.
     *
     * @param setting           the setting's name
     * @param group             the group; null for every question of the set
     * @param questions         questions counted
     * @param reasons           questions per reason, every reason present
     * @param documentQuestions questions that name an expected document
     * @param documentInTop3    how many of those have a chunk of it in the first 3 results
     */
    public record MissSummary(String setting, @Nullable String group, int questions, Map<MissReason, Integer> reasons,
                              int documentQuestions, int documentInTop3) {
    }

    /**
     * @param summary           every setting of the live index over every question
     * @param groups            the same per group; empty when no question has a group
     * @param comparable        ids of the questions every index in the report can be graded on; empty
     *                          without baselines, as are the next two
     * @param notComparable     ids of the others
     * @param comparableSummary every setting, the baselines' first, over the comparable questions
     * @param misses            every setting, the baselines' first, over every question, then the same per
     *                          group; graded as {@code firstRelevant}
     */
    public record EvaluationReport(Context context, List<SettingSummary> summary, List<GroupSummary> groups,
                                   List<QuestionReport> questions, long tookMs, List<String> comparable,
                                   List<String> notComparable, List<SettingSummary> comparableSummary,
                                   List<MissSummary> misses) {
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
        // Validates projects and k with the search rules and gives the default weight; the text is a placeholder.
        SearchService.Query base = search.query("evaluate", set.projects(), SearchMode.HYBRID,
                set.k() == null ? DEFAULT_K : set.k(), null, null);
        int k = base.limit();
        List<Double> weights = weights(set.questionWeights(), base.questionWeight());
        List<Integer> counts = counts(set.maxQuestions());
        List<Double> facetWeights = facetWeights(set.facetWeights());
        List<Integer> depths = rerankDepths(set.rerankDepths());
        List<Boolean> glossary = switches("glossary", set.glossary());
        List<Boolean> merging = switches("mergeDuplicates", set.mergeDuplicates());
        List<Setting> live = settings(modes, weights, counts, facetWeights, glossary, merging, depths);
        List<BaselineLevel> levels = levels(set.baselines());
        List<Setting> settings = new ArrayList<>(baselineSettings(levels, modes));
        settings.addAll(live);
        Set<Integer> questionCounts = new TreeSet<>();
        live.stream().filter(Setting::searchesQuestions).forEach(s -> questionCounts.add(s.maxQuestions()));
        // VECTOR alone needs no keyword list and KEYWORD alone needs no embedding.
        SearchMode retrieveMode = modes.contains(SearchMode.HYBRID)
                || modes.contains(SearchMode.VECTOR) && modes.contains(SearchMode.KEYWORD) ? SearchMode.HYBRID
                : modes.getFirst();
        int candidates = search.candidates(SearchMode.HYBRID, 0, k);
        boolean holdout = set.holdsOutOwnQuestion();
        // Before the first question, so a baseline that is not built is refused without work.
        Map<BaselineLevel, List<BaselineSearch.Gap>> gaps = levels.isEmpty() ? Map.of()
                : search.baselineGaps(base.projectIds(), levels, retrieveMode);
        boolean useFacets = facetWeights.stream().anyMatch(w -> w > 0);
        int largestDepth = depths.stream().mapToInt(Integer::intValue).max().orElse(0);
        if (largestDepth > 0) {
            search.requireReranker();
        }
        SearchFacets.Known known = useFacets || largestDepth > 0 ? search.knownFacets(base.projectIds()) : null;
        EvaluationReranking reranking = largestDepth > 0
                ? EvaluationReranking.start(search.reranker(), known, largestDepth) : null;

        boolean useTerms = live.stream().anyMatch(Setting::glossary);
        List<Glossary.Term> terms = useTerms ? search.terms(base.projectIds()) : List.of();

        Map<String, List<Integer>> ranks = new LinkedHashMap<>();
        Map<String, List<Integer>> comparableRanks = new LinkedHashMap<>();
        settings.forEach(s -> {
            ranks.put(s.name(), new ArrayList<>());
            comparableRanks.put(s.name(), new ArrayList<>());
        });
        List<String> comparable = new ArrayList<>();
        List<String> notComparable = new ArrayList<>();
        List<QuestionReport> reports = new ArrayList<>();
        SearchService.Retrievals last = null;
        for (Question q : questions) {
            String text = q.question().strip();
            SearchService.Retrievals retrievals = search.retrieveAll(text, base.projectIds(), retrieveMode,
                    candidates, questionCounts, holdout ? holdout(text) : null);
            last = retrievals;
            SearchFacets.Scope scope = useFacets ? known.scope(text) : null;
            SearchService.Retrievals within = scope == null || scope.isEmpty() ? null
                    : search.retrieveWithin(text, base.projectIds(), retrieveMode, candidates, questionCounts,
                    holdout ? holdout(text) : null, retrievals.query(), scope.documents(), List.of());
            List<Glossary.Match> matches = useTerms ? SearchService.matches(text, terms) : null;
            // Null where the glossary changes nothing, so those settings rank the lists they share.
            List<Ranked> byTerm = matches == null || matches.isEmpty() ? null
                    : search.keyword(text, QueryCodes.of(text), base.projectIds(), null, candidates, terms);
            List<Ranked> byTermWithin = byTerm == null || within == null ? null
                    : search.keyword(text, QueryCodes.of(text), base.projectIds(), scope.documents(), candidates, terms);
            Map<BaselineLevel, SearchService.Retrieval> baselines = new EnumMap<>(BaselineLevel.class);
            for (BaselineLevel level : levels) {
                baselines.put(level, search.retrieveBaseline(text, base.projectIds(), retrieveMode, candidates, level,
                        retrievals.query()));
            }
            Map<Setting, List<Rrf.Fused>> pools = new LinkedHashMap<>();
            Map<Setting, Map<UUID, String>> matched = new LinkedHashMap<>();
            Set<UUID> ids = new HashSet<>();
            Set<UUID> baselineIds = new HashSet<>();
            for (Setting s : settings) {
                SearchService.Retrieval retrieval = s.baseline() == null ? retrievals.forMax(s.maxQuestions())
                        : baselines.get(s.baseline());
                SearchService.Retrieval scoped = within == null || s.facetWeight() == 0 ? null
                        : within.forMax(s.maxQuestions());
                if (s.glossary() && byTerm != null) {
                    retrieval = retrieval.withKeyword(byTerm);
                    scoped = scoped == null ? null : scoped.withKeyword(byTermWithin);
                }
                // Every candidate, not k: the first k are what a search returns, the rest tell a
                // ranking miss from a passage that no list found.
                List<Rrf.Fused> pool = SearchService.rank(s.mode(), retrieval, scoped, Integer.MAX_VALUE, search.rrfK(),
                        s.questionWeight(), s.facetWeight());
                pools.put(s, pool);
                matched.put(s, SearchService.matchedQuestions(retrieval, scoped));
                Set<UUID> into = s.baseline() == null ? ids : baselineIds;
                pool.forEach(f -> into.add(f.chunkId()));
            }
            Map<UUID, ChunkDetail> details = new HashMap<>(repository.details(ids));
            if (!baselineIds.isEmpty()) {
                details.putAll(search.baselineDetails(baselineIds));
            }
            Map<Setting, Map<UUID, List<Rrf.Fused>>> copies = new HashMap<>();
            pools.replaceAll((s, pool) -> s.mergeDuplicates() ? SearchService.merge(pool, details,
                    s.facetWeight() == 0 ? Set.of() : scope.documents(), copies.computeIfAbsent(s, x -> new HashMap<>()))
                    : pool);
            if (reranking != null) {
                rerank(text, pools, details, reranking);
            }
            Expect common = levels.isEmpty() ? null : comparable(q.expect(), levels);
            if (!levels.isEmpty()) {
                (common == null ? notComparable : comparable).add(q.id());
            }
            Map<String, Integer> first = new LinkedHashMap<>();
            Map<String, Integer> firstComparable = new LinkedHashMap<>();
            Map<String, List<ShownHit>> top = new LinkedHashMap<>();
            Map<String, Integer> candidateRanks = new LinkedHashMap<>();
            Map<String, Integer> documentRanks = new LinkedHashMap<>();
            Map<String, MissReason> reasons = new LinkedHashMap<>();
            Expect document = documentOnly(q.expect());
            for (Setting s : settings) {
                List<Rrf.Fused> pool = pools.get(s);
                Map<UUID, List<Rrf.Fused>> others = copies.getOrDefault(s, Map.of());
                List<List<ChunkDetail>> all = pool.stream().filter(f -> details.containsKey(f.chunkId()))
                        .map(f -> withCopies(f, others, details)).toList();
                int candidateRank = Relevance.firstRelevantOf(all, q.expect());
                Integer documentRank = document == null ? null : Relevance.firstRelevantOf(all, document);
                candidateRanks.put(s.name(), candidateRank);
                if (documentRank != null) {
                    documentRanks.put(s.name(), documentRank);
                }
                reasons.put(s.name(), MissReason.of(candidateRank, documentRank));
                List<Rrf.Fused> list = pool.stream().limit(k).filter(f -> details.containsKey(f.chunkId())).toList();
                List<List<ChunkDetail>> chunks = list.stream().map(f -> withCopies(f, others, details)).toList();
                int rank = Relevance.firstRelevantOf(chunks, q.expect());
                first.put(s.name(), rank);
                ranks.get(s.name()).add(rank);
                if (common != null) {
                    int commonRank = Relevance.firstRelevantOf(chunks, common);
                    firstComparable.put(s.name(), commonRank);
                    comparableRanks.get(s.name()).add(commonRank);
                }
                List<ShownHit> shown = new ArrayList<>();
                for (int i = 0; i < Math.min(TOP_SHOWN, chunks.size()); i++) {
                    ChunkDetail d = chunks.get(i).getFirst();
                    String question = SearchService.byQuestion(list.get(i)) ? matched.get(s).get(d.chunkId()) : null;
                    shown.add(new ShownHit(i + 1, d.document(), d.pageLabels(), d.sectionPath(), d.kind(),
                            chunks.get(i).stream().anyMatch(c -> Relevance.relevant(c, q.expect())), question));
                }
                top.put(s.name(), shown);
            }
            reports.add(new QuestionReport(q.id(), q.question(), q.group(), first, firstComparable, top,
                    candidateRanks, documentRanks, reasons, scope, matches));
        }
        SearchService.Retrieval lastBase = last == null ? null : last.base();
        Context context = new Context(base.projectIds(), k, search.rrfK(), weights, counts,
                lastBase == null || lastBase.space() == null ? null : SpaceInfo.of(lastBase.space()),
                lastBase == null ? List.of() : lastBase.instructions(), repository.chunkerVersions(base.projectIds()),
                holdout, gaps, facetWeights, depths, reranking == null ? null : reranking.use(), glossary, merging);
        return new EvaluationReport(context, summarize(live, ranks, k), groups(questions, live, ranks, k), reports,
                (System.nanoTime() - start) / 1_000_000, comparable, notComparable,
                levels.isEmpty() ? List.of() : summarize(settings, comparableRanks, k), misses(settings, reports));
    }

    /** The result as shown first, then its copies. */
    private static List<ChunkDetail> withCopies(Rrf.Fused result, Map<UUID, List<Rrf.Fused>> copies,
                                                Map<UUID, ChunkDetail> details) {
        List<ChunkDetail> all = new ArrayList<>(List.of(details.get(result.chunkId())));
        copies.getOrDefault(result.chunkId(), List.of()).forEach(c -> all.add(details.get(c.chunkId())));
        return all;
    }

    /**
     * Replaces the candidates of every reranked setting by the reranker's order. A chunk replaced by a
     * newer run since it was retrieved has no text to score and leaves the list.
     */
    private static void rerank(String question, Map<Setting, List<Rrf.Fused>> pools, Map<UUID, ChunkDetail> details,
                               EvaluationReranking reranking) {
        Set<UUID> ids = new LinkedHashSet<>();
        pools.replaceAll((s, pool) -> s.rerankDepth() == 0 ? pool
                : pool.stream().filter(f -> details.containsKey(f.chunkId())).toList());
        pools.forEach((s, pool) -> pool.stream().limit(s.rerankDepth()).forEach(f -> ids.add(f.chunkId())));
        Map<UUID, Double> scores = reranking.score(question, ids, details);
        pools.replaceAll((s, pool) -> s.rerankDepth() == 0 ? pool
                : EvaluationReranking.order(pool, scores, s.rerankDepth()));
    }

    /** The expectation "any chunk of these documents", or null when the question names none. */
    static @Nullable Expect documentOnly(Expect expect) {
        return expect.documents().isEmpty() ? null : new Expect(null, null, null, expect.documents());
    }

    /**
     * The reasons counted per setting: over every question, then per group in the order the groups
     * first appear, with {@link #UNGROUPED} last; no groups when no question has one.
     */
    static List<MissSummary> misses(List<Setting> settings, List<QuestionReport> reports) {
        List<MissSummary> misses = new ArrayList<>();
        settings.forEach(s -> misses.add(misses(s.name(), null, reports)));
        if (reports.stream().allMatch(q -> q.group() == null)) {
            return List.copyOf(misses);
        }
        Map<String, List<QuestionReport>> members = new LinkedHashMap<>();
        reports.stream().filter(q -> q.group() != null)
                .forEach(q -> members.computeIfAbsent(q.group(), g -> new ArrayList<>()).add(q));
        List<QuestionReport> ungrouped = reports.stream().filter(q -> q.group() == null).toList();
        if (!ungrouped.isEmpty()) {
            members.put(UNGROUPED, ungrouped);
        }
        members.forEach((group, mine) -> settings.forEach(s -> misses.add(misses(s.name(), group, mine))));
        return List.copyOf(misses);
    }

    private static MissSummary misses(String setting, @Nullable String group, List<QuestionReport> reports) {
        Map<MissReason, Integer> reasons = new EnumMap<>(MissReason.class);
        for (MissReason reason : MissReason.values()) {
            reasons.put(reason, 0); // a reason that never occurs is reported as 0, not left out
        }
        int named = 0;
        int inTop3 = 0;
        for (QuestionReport q : reports) {
            reasons.merge(q.missReason().get(setting), 1, Integer::sum);
            Integer rank = q.documentRank().get(setting);
            if (rank != null) {
                named++;
                inTop3 += rank >= 1 && rank <= DOCUMENT_TOP ? 1 : 0;
            }
        }
        return new MissSummary(setting, group, reports.size(), reasons, named, inTop3);
    }

    private static List<SettingSummary> summarize(List<Setting> settings, Map<String, List<Integer>> ranks, int k) {
        return settings.stream().map(s -> new SettingSummary(s, Relevance.summarize(ranks.get(s.name()), k))).toList();
    }

    /**
     * The expectation every index of the report is graded by, or null when one of them cannot be.
     * SIMPLE chunks have no section path, so with SIMPLE nothing is graded by sections; STRUCTURE has
     * all that the live index has.
     */
    static @Nullable Expect comparable(Expect expect, List<BaselineLevel> levels) {
        return levels.contains(BaselineLevel.SIMPLE) ? expect.withoutSections() : expect;
    }

    /**
     * The hash a question is held out by: SHA-256 of its text as searched (stripped), in UTF-8,
     * lowercase hex, which is what {@code gata_chunk_questions.question_sha256} holds for the same
     * text. Stored questions are stored cleaned, without surrounding whitespace, so a set written by
     * the question export matches exactly; a question reworded by hand matches nothing and is
     * searched as any other query.
     */
    static String holdout(String questionText) {
        return Hashes.sha256Hex(questionText);
    }

    /**
     * The scores per group, from the ranks already computed: {@code ranks} holds, per setting
     * name, one first-relevant rank per question in question order. Groups come in the order they
     * first appear in the set, with {@link #UNGROUPED} last; empty when no question has a group,
     * since the overall summary already says everything.
     */
    static List<GroupSummary> groups(List<Question> questions, List<Setting> settings,
                                     Map<String, List<Integer>> ranks, int k) {
        if (questions.stream().allMatch(q -> q.group() == null)) {
            return List.of();
        }
        Map<String, List<Integer>> members = new LinkedHashMap<>();
        List<Integer> ungrouped = new ArrayList<>();
        for (int i = 0; i < questions.size(); i++) {
            String group = questions.get(i).group();
            if (group == null) {
                ungrouped.add(i);
            } else {
                members.computeIfAbsent(group, g -> new ArrayList<>()).add(i);
            }
        }
        if (!ungrouped.isEmpty()) {
            members.put(UNGROUPED, ungrouped);
        }
        List<GroupSummary> groups = new ArrayList<>();
        members.forEach((group, indexes) -> {
            List<SettingSummary> summary = settings.stream().map(s -> {
                List<Integer> all = Objects.requireNonNull(ranks.get(s.name()), s.name());
                List<Integer> mine = indexes.stream().map(all::get).toList();
                return new SettingSummary(s, Relevance.summarize(mine, k));
            }).toList();
            groups.add(new GroupSummary(group, indexes.size(), summary));
        });
        return List.copyOf(groups);
    }

    /**
     * The grid, in the order of the set's modes, then weights, then counts. KEYWORD appears once;
     * a weight of 0 once per mode, since it searches no questions and no count changes it. Each of these
     * comes at every facet weight, with and without the glossary and merged duplicates as asked, and at every
     * rerank depth.
     */
    static List<Setting> settings(List<SearchMode> modes, List<Double> weights, List<Integer> counts,
                                  List<Double> facetWeights, List<Boolean> glossary, List<Boolean> merging,
                                  List<Integer> rerankDepths) {
        Set<Setting> settings = new LinkedHashSet<>();
        for (SearchMode mode : modes) {
            for (double w : weights) {
                for (int n : counts) {
                    Setting setting = Setting.of(mode, w, n);
                    facetWeights.forEach(f -> glossary.forEach(g -> merging.forEach(m ->
                            rerankDepths.forEach(d -> settings.add(setting.with(f, g, m, d))))));
                }
            }
        }
        return List.copyOf(settings);
    }

    /** Each level in each mode; weights and counts do not apply, since a baseline has no questions. */
    static List<Setting> baselineSettings(List<BaselineLevel> levels, List<SearchMode> modes) {
        return levels.stream().flatMap(level -> modes.stream().map(mode -> Setting.of(level, mode))).toList();
    }

    /** The set's baselines, duplicates dropped; none when absent. */
    static List<BaselineLevel> levels(@Nullable List<BaselineLevel> given) {
        if (given == null) {
            return List.of();
        }
        if (given.stream().anyMatch(Objects::isNull)) {
            throw new SearchException.Invalid("baselines must not contain an empty value");
        }
        return List.copyOf(new LinkedHashSet<>(given));
    }

    /** The set's weights, each 0 to 1, duplicates dropped; the configured weight when none are given. */
    static List<Double> weights(@Nullable List<Double> given, double configured) {
        if (given == null || given.isEmpty()) {
            return List.of(configured);
        }
        Set<Double> weights = new LinkedHashSet<>();
        for (Double w : given) {
            if (w == null) {
                throw new SearchException.Invalid("questionWeights must not contain an empty value");
            }
            weights.add(SearchService.checkQuestionWeight(w) == 0 ? 0.0 : w); // -0.0 and 0.0 are one weight
        }
        if (weights.size() > MAX_WEIGHTS) {
            throw new SearchException.Invalid("At most " + MAX_WEIGHTS + " questionWeights per evaluation");
        }
        return List.copyOf(weights);
    }

    /** The set's counts, each 1 to 20, duplicates dropped; every stored question when none are given. */
    static List<Integer> counts(@Nullable List<Integer> given) {
        if (given == null || given.isEmpty()) {
            return List.of(SearchService.MAX_QUESTIONS);
        }
        Set<Integer> counts = new LinkedHashSet<>();
        for (Integer n : given) {
            if (n == null) {
                throw new SearchException.Invalid("maxQuestions must not contain an empty value");
            }
            counts.add(SearchService.checkMaxQuestions(n));
        }
        if (counts.size() > MAX_COUNTS) {
            throw new SearchException.Invalid("At most " + MAX_COUNTS + " maxQuestions values per evaluation");
        }
        return List.copyOf(counts);
    }

    /** The set's facet weights, each 0 to 2, duplicates dropped; 0 alone when none are given. */
    static List<Double> facetWeights(@Nullable List<Double> given) {
        if (given == null || given.isEmpty()) {
            return List.of(0.0);
        }
        Set<Double> weights = new LinkedHashSet<>();
        for (Double w : given) {
            if (w == null) {
                throw new SearchException.Invalid("facetWeights must not contain an empty value");
            }
            weights.add(SearchService.checkFacetWeight(w) == 0 ? 0.0 : w);
        }
        if (weights.size() > MAX_FACET_WEIGHTS) {
            throw new SearchException.Invalid("At most " + MAX_FACET_WEIGHTS + " facetWeights per evaluation");
        }
        return List.copyOf(weights);
    }

    /** The set's values of a switch, duplicates dropped; off alone when none are given. */
    static List<Boolean> switches(String name, @Nullable List<Boolean> given) {
        if (given == null || given.isEmpty()) {
            return List.of(false);
        }
        if (given.stream().anyMatch(Objects::isNull)) {
            throw new SearchException.Invalid(name + " must not contain an empty value");
        }
        return List.copyOf(new LinkedHashSet<>(given));
    }

    /** The set's rerank depths, each 0 to 200, duplicates dropped; 0 alone when none are given. */
    static List<Integer> rerankDepths(@Nullable List<Integer> given) {
        if (given == null || given.isEmpty()) {
            return List.of(0);
        }
        Set<Integer> depths = new LinkedHashSet<>();
        for (Integer d : given) {
            if (d == null || d < 0 || d > MAX_DEPTH) {
                throw new SearchException.Invalid("rerankDepths must be between 0 and " + MAX_DEPTH);
            }
            depths.add(d);
        }
        if (depths.size() > MAX_DEPTHS) {
            throw new SearchException.Invalid("At most " + MAX_DEPTHS + " rerankDepths per evaluation");
        }
        return List.copyOf(depths);
    }

    /**
     * Every question needs text and an expectation; ids are filled ("q1") and must be unique. A
     * group may not be named {@link #UNGROUPED}, which would merge it with the questions that have none.
     */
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
            if (UNGROUPED.equals(q.group())) {
                throw new SearchException.Invalid("Question " + id + " uses the reserved group " + UNGROUPED);
            }
            if (!ids.add(id)) {
                throw new SearchException.Invalid("Question id " + id + " is used twice");
            }
            valid.add(new Question(id, q.question(), q.group(), q.expect()));
        }
        return valid;
    }
}
