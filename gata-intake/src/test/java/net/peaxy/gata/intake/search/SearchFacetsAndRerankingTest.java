package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.embedding.EmbeddingSpec;
import net.peaxy.gata.core.embedding.QuerySpec;
import net.peaxy.gata.core.facet.FacetKind;
import net.peaxy.gata.core.facet.FacetStatus;
import net.peaxy.gata.core.rerank.RerankProbe;
import net.peaxy.gata.core.search.Glossary;
import net.peaxy.gata.core.search.Ranked;
import net.peaxy.gata.core.search.Rrf;
import net.peaxy.gata.core.search.SearchMode;
import net.peaxy.gata.intake.embedding.EmbeddingService;
import net.peaxy.gata.intake.embedding.instruction.ProjectQueryInstructionRepository;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import net.peaxy.gata.intake.rerank.RerankProperties;
import net.peaxy.gata.intake.rerank.RerankService;
import net.peaxy.gata.intake.search.ChunkSearchRepository.ChunkDetail;
import net.peaxy.gata.intake.search.ChunkSearchRepository.QuestionHit;
import net.peaxy.gata.intake.search.EvaluationService.EvaluationReport;
import net.peaxy.gata.intake.search.EvaluationService.QuestionReport;
import net.peaxy.gata.intake.search.EvaluationSet.Expect;
import net.peaxy.gata.intake.search.EvaluationSet.Question;
import net.peaxy.gata.intake.search.SearchFacets.Row;
import net.peaxy.gata.intake.search.SearchService.Options;
import net.peaxy.gata.intake.search.SearchService.Query;
import net.peaxy.gata.intake.search.SearchService.SearchResult;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Facets and reranking through the real SearchService and EvaluationService. Three documents: 520.pdf
 * (Peterbilt 520, proposed), 579.pdf (Peterbilt 579, confirmed) and other.pdf without facets. The content
 * list finds chunks 1 to 6, of 579.pdf and other.pdf in turn; chunk 9, of 520.pdf, is found only within
 * that document.
 */
class SearchFacetsAndRerankingTest {

    private static final UUID PROJECT = new UUID(0, 1);
    private static final UUID DOC_520 = new UUID(5, 520), DOC_579 = new UUID(5, 579), OTHER = new UUID(5, 1);
    private static final EmbeddingSpace SPACE = space();
    private static final String NAMED = "Where is the dimmer on a Peterbilt 520?";
    private static final String UNNAMED = "Where is the dimmer?";
    private static final Options CONFIGURED = new Options(null, null, null, null);

    private final Live live = new Live();
    private final Facets facets = new Facets();
    private final Reranker reranker = new Reranker();
    private final Terms glossary = new Terms();
    private final Embeddings embeddings = new Embeddings();
    private final SearchService search = new SearchService(live, null, new Spaces(), embeddings, null,
            new Instructions(), new SearchProperties(100, "off", 60, 10, 100, 3, 0.9, 5, 0, false, false), facets, reranker, glossary);
    private final EvaluationService evaluation = new EvaluationService(search, live);

    // ---------------------------------------------------------------- search

    @Test
    void aQueryThatNamesATruckIsAlsoSearchedWithinItsManual() {
        SearchResult r = search.search(query(NAMED, SearchMode.HYBRID, 3, 1, false));

        assertEquals(Set.of(DOC_520), r.facets().documents());
        SearchFacets.FacetMatch match = r.facets().matches().getFirst();
        assertEquals("520", match.value());
        assertEquals(List.of(new SearchFacets.MatchedDocument(DOC_520, "520.pdf", FacetStatus.PROPOSED)), match.documents());
        SearchHit nine = r.hits().stream().filter(h -> h.chunkId().equals(chunk(9))).findFirst().orElseThrow();
        assertEquals(new Rrf.ScopedRanks(1, 1, 1), nine.scopedRanks());
        assertEquals(0, nine.contentRank());
        assertEquals("question 9", nine.matchedQuestion(), "found through a question of the scope alone");
        assertEquals(1, nine.rank());
        assertEquals(1, embeddings.calls);
    }

    @Test
    void withoutEquipmentOrWeightTheSearchIsTheOneWithoutFacets() {
        for (SearchMode mode : SearchMode.values()) {
            SearchResult plain = search.search(query(NAMED, mode, 3, 0, false));
            int depth = live.depth;
            assertEquals(plain.hits(), search.search(query(UNNAMED, mode, 3, 1, false)).hits());
            assertEquals(depth, live.depth, "the same candidates");
        }
        assertEquals(List.of(), live.scopes);
        assertEquals(3, facets.reads, "read only at a weight above 0");
    }

    @Test
    void theRerankerDecidesTheOrderOfTheFirstCandidates() {
        SearchResult r = search.search(contentOnly(2));

        assertTrue(r.reranked());
        assertEquals(4, live.depth, "as deep as the reranker reads, not the 2 results");
        assertEquals(4, reranker.passages.getFirst().size());
        reranker.passages.clear();
        reranker.best = "text 4";
        SearchHit first = search.search(contentOnly(2)).hits().getFirst();
        assertEquals(chunk(4), first.chunkId());
        assertEquals(1, first.rank());
        assertEquals(4, first.fusedRank());
        assertEquals(Double.valueOf(0.9), first.rerankScore());
        assertTrue(reranker.passages.getFirst().getFirst().startsWith("Covers: Peterbilt 579\n"), "the facets of its document");
    }

    @Test
    void aRerankerThatDoesNotAnswerLeavesTheFusedOrder() {
        reranker.down = true;
        SearchResult r = search.search(query(UNNAMED, SearchMode.HYBRID, 3, 0, true));

        assertFalse(r.reranked());
        assertEquals(search.search(query(UNNAMED, SearchMode.HYBRID, 3, 0, false)).hits(), r.hits());
        assertNull(r.hits().getFirst().rerankScore());
    }

    @Test
    void defaultsAndBadValues() {
        Query q = search.query(UNNAMED, List.of(PROJECT), null, null, null, null, CONFIGURED);
        assertEquals(0.0, q.facetWeight());
        assertTrue(q.rerank(), "a configured reranker is used unless the request says no");
        assertFalse(search.query(UNNAMED, List.of(PROJECT), null, null, null, null, new Options(null, false, null, null)).rerank());
        for (double bad : new double[]{-0.1, 2.1, Double.NaN}) {
            assertThrows(SearchException.Invalid.class, () -> search.query(UNNAMED, List.of(PROJECT), null, null, null, null, new Options(bad, null, null, null)));
        }
        reranker.on = false;
        assertFalse(search.query(UNNAMED, List.of(PROJECT), null, null, null, null, CONFIGURED).rerank());
        assertThrows(SearchException.Invalid.class, () -> search.query(UNNAMED, List.of(PROJECT), null, null, null, null, new Options(null, true, null, null)));
    }

    @Test
    void sameTextIsShownOnceWithItsCopies() {
        live.sameAsOne = 4;
        SearchResult r = search.search(new Query(UNNAMED, List.of(PROJECT), SearchMode.VECTOR, 5, 0, 20, 0, false, false, true));

        assertEquals(List.of(chunk(1), chunk(2), chunk(3), chunk(5)), r.hits().stream().map(SearchHit::chunkId).toList());
        assertEquals(List.of(new SearchHit.Copy(chunk(4), OTHER, "other.pdf", "", List.of("p4"))), r.hits().getFirst().copies());
        assertEquals(List.of(), r.hits().get(1).copies());
    }

    @Test
    void theCopyOfTheManualTheQueryNamesIsShown() {
        live.sameAsOne = 9;
        SearchResult r = search.search(new Query(NAMED, List.of(PROJECT), SearchMode.HYBRID, 3, 0, 20, 0.5, false, false, true));

        assertEquals(chunk(9), r.hits().getFirst().chunkId(), "at the place of chunk 1");
        assertEquals(chunk(1), r.hits().getFirst().copies().getFirst().chunkId());
    }

    @Test
    void theGlossaryIsReadAndUsedOnlyForKeywords() {
        String text = "When is the DPF cleaned?";
        SearchResult r = search.search(new Query(text, List.of(PROJECT), SearchMode.KEYWORD, 3, 0, 20, 0, false, true, false));
        assertEquals(List.of(chunk(9)), r.hits().stream().map(SearchHit::chunkId).toList());
        assertEquals("DPF", r.terms().getFirst().matched());

        assertEquals(List.of(), search.search(new Query(text, List.of(PROJECT), SearchMode.VECTOR, 3, 0, 20, 0, false, true, false)).terms());
        assertEquals(List.of(), search.search(query(text, SearchMode.KEYWORD, 3, 0, false)).terms());
        assertEquals(1, glossary.reads);
    }

    // ---------------------------------------------------------------- evaluation

    @Test
    void glossaryAndMergingJoinTheGrid() {
        live.sameAsOne = 9;
        List<Boolean> both = List.of(false, true);
        EvaluationReport r = evaluation.evaluate(set(null, null, both, both, question("a", "When is the DPF cleaned?"),
                question("b", UNNAMED)));

        assertEquals(List.of("HYBRID w0", "HYBRID w0 md", "HYBRID w0 gl", "HYBRID w0 gl md"),
                r.summary().stream().map(s -> s.setting().name()).toList());
        QuestionReport a = r.questions().getFirst();
        assertEquals(Integer.valueOf(0), a.firstRelevant().get("HYBRID w0"));
        assertEquals(Integer.valueOf(2), a.firstRelevant().get("HYBRID w0 gl"));
        assertEquals(Integer.valueOf(1), a.firstRelevant().get("HYBRID w0 gl md"), "chunk 1 is shown and lists the page that answers");
        assertTrue(a.top().get("HYBRID w0 gl md").getFirst().relevant());
        assertEquals("DPF", a.terms().getFirst().shortForm());
        QuestionReport b = r.questions().get(1);
        assertEquals(List.of(), b.terms());
        assertEquals(b.top().get("HYBRID w0"), b.top().get("HYBRID w0 gl"));
        assertEquals(1, glossary.reads);
    }

    @Test
    void vectorHasNoGlossary() {
        List<EvaluationService.Setting> settings = EvaluationService.settings(List.of(SearchMode.VECTOR), List.of(0.0),
                List.of(20), List.of(0.0), List.of(false, true), List.of(false), List.of(0));
        assertEquals(List.of("VECTOR w0"), settings.stream().map(EvaluationService.Setting::name).toList());
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.switches("glossary", Arrays.asList(true, null)));
    }

    @Test
    void theRerankerReadsEachTextOnce() {
        live.sameAsOne = 2;
        evaluation.evaluate(set(null, List.of(4), null, List.of(true), question("a", UNNAMED)));

        List<String> sent = reranker.passages.getFirst();
        assertEquals(4, sent.size());
        assertEquals(1L, sent.stream().filter(p -> p.endsWith("text 1")).count());
    }

    @Test
    void facetsAndDepthsJoinTheGrid() {
        reranker.best = "text 9";
        EvaluationReport r = evaluation.evaluate(set(List.of(0.0, 1.0), List.of(0, 4), question("a", NAMED), question("b", UNNAMED)));

        assertEquals(List.of("HYBRID w0", "HYBRID w0 rr4", "HYBRID w0 f1", "HYBRID w0 f1 rr4"),
                r.summary().stream().map(s -> s.setting().name()).toList());
        QuestionReport a = r.questions().getFirst();
        assertEquals(Integer.valueOf(0), a.firstRelevant().get("HYBRID w0"));
        assertEquals(MissReason.DOCUMENT, a.missReason().get("HYBRID w0"));
        assertEquals(Integer.valueOf(0), a.firstRelevant().get("HYBRID w0 rr4"), "a reranker cannot raise what was not found");
        assertEquals(Integer.valueOf(2), a.firstRelevant().get("HYBRID w0 f1"), "level with chunk 1, whose lists come first");
        assertEquals(Integer.valueOf(1), a.firstRelevant().get("HYBRID w0 f1 rr4"));
        assertEquals(Set.of(DOC_520), a.facets().documents());
        assertEquals(Set.of(), r.questions().get(1).facets().documents());
        assertEquals(r.questions().get(1).top().get("HYBRID w0"), r.questions().get(1).top().get("HYBRID w0 f1"));
        assertEquals(List.of(0.0, 1.0), r.context().facetWeights());
        assertEquals(List.of(0, 4), r.context().rerankDepths());
        assertEquals("test-reranker", r.context().reranker().model());
        assertEquals(4, r.context().reranker().passages());
        assertEquals(2, embeddings.calls, "one per question, whatever the grid");
        assertEquals(1, facets.reads);
    }

    @Test
    void everyPassageOfAQuestionIsScoredOnce() {
        evaluation.evaluate(set(List.of(0.0, 0.5, 1.0), List.of(0, 2, 4), question("a", NAMED)));

        List<String> sent = reranker.passages.stream().flatMap(List::stream).toList();
        assertEquals(sent.size(), Set.copyOf(sent).size());
        assertTrue(reranker.passages.stream().allMatch(p -> p.size() <= 4), "calls of a search's size");
    }

    @Test
    void aSetThatNamesNeitherIsScoredWithoutEither() {
        EvaluationReport r = evaluation.evaluate(set(null, null, question("a", NAMED)));

        assertEquals(List.of("HYBRID w0"), r.summary().stream().map(s -> s.setting().name()).toList());
        assertNull(r.questions().getFirst().facets());
        assertNull(r.context().reranker());
        assertEquals(0, facets.reads);
        assertEquals(List.of(), reranker.passages);
    }

    @Test
    void aRerankerThatCannotBeUsedStopsTheEvaluationBeforeItsFirstQuestion() {
        reranker.meaningless = true;
        assertThrows(SearchException.RerankerUnusable.class, () -> evaluation.evaluate(set(null, List.of(20), question("a", NAMED))));
        reranker.on = false;
        assertThrows(SearchException.Invalid.class, () -> evaluation.evaluate(set(null, List.of(20), question("a", NAMED))));
        assertEquals(0, embeddings.calls);
    }

    @Test
    void weightsAndDepthsAreCheckedAndDistinct() {
        assertEquals(List.of(0.0, 1.0), EvaluationService.facetWeights(List.of(0.0, -0.0, 1.0, 1.0)));
        assertEquals(List.of(0, 20), EvaluationService.rerankDepths(List.of(0, 20, 20)));
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.facetWeights(List.of(2.5)));
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.facetWeights(Arrays.asList(1.0, null)));
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.rerankDepths(List.of(201)));
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.rerankDepths(List.of(1, 2, 3, 4, 5)));
        EvaluationSet parsed = evaluation.parse("facetWeights: [0, 0.5]\nrerankDepths: [0, 20]\nquestions: []");
        assertEquals(List.of(0.0, 0.5), parsed.facetWeights());
        assertEquals(List.of(0, 20), parsed.rerankDepths());
    }

    @Test
    void percentilesAreMeasuredValues() {
        assertNull(EvaluationReranking.percentile(List.of(), 0.5));
        assertEquals(Long.valueOf(7), EvaluationReranking.percentile(List.of(7L), 0.95));
        List<Long> twenty = IntStream.rangeClosed(1, 20).mapToObj(i -> (long) i).toList();
        assertEquals(Long.valueOf(10), EvaluationReranking.percentile(twenty, 0.5));
        assertEquals(Long.valueOf(19), EvaluationReranking.percentile(twenty, 0.95));
    }

    // ---------------------------------------------------------------- fixtures

    private static Query query(String text, SearchMode mode, int limit, double facetWeight, boolean rerank) {
        return new Query(text, List.of(PROJECT), mode, limit, 0.9, 20, facetWeight, rerank, false, false);
    }

    private static Query contentOnly(int limit) {
        return new Query(UNNAMED, List.of(PROJECT), SearchMode.VECTOR, limit, 0, 20, 0, true, false, false);
    }

    private static EvaluationSet set(@Nullable List<Double> facetWeights, @Nullable List<Integer> depths, Question... questions) {
        return set(facetWeights, depths, null, null, questions);
    }

    private static EvaluationSet set(@Nullable List<Double> facetWeights, @Nullable List<Integer> depths,
                                     @Nullable List<Boolean> glossary, @Nullable List<Boolean> merging, Question... questions) {
        return new EvaluationSet(List.of(PROJECT), 5, List.of(SearchMode.HYBRID), List.of(0.0), null, List.of(questions),
                null, null, facetWeights, depths, glossary, merging);
    }

    private static Question question(String id, String text) {
        return new Question(id, text, null, new Expect(List.of("p9"), null, null, List.of("520.pdf")));
    }

    private static UUID chunk(int n) {
        return new UUID(1, n);
    }

    private static List<Ranked> ranked(int from, int to) {
        return IntStream.rangeClosed(from, to).mapToObj(i -> new Ranked(chunk(i), 0.1 * i)).toList();
    }

    private static EmbeddingSpace space() {
        EmbeddingSpec spec = EmbeddingSpec.of("test/model", "a".repeat(40), 3, EmbeddingSpec.Pooling.LAST_TOKEN, true,
                EmbeddingSpec.TEXT, "b".repeat(64));
        return new EmbeddingSpace((short) 1, spec.name(), spec, "{instruction}{query}", "Find it", 8192, 1,
                EmbeddingSpace.IndexPrecision.HALFVEC, 16, 64, 0.999, EmbeddingSpace.SpaceStatus.ACTIVE, Instant.EPOCH,
                Instant.EPOCH, null);
    }

    private static final class Live extends ChunkSearchRepository {

        final List<Collection<UUID>> scopes = new ArrayList<>();
        int depth;
        /** The chunk with the text of chunk 1; none at 0. */
        int sameAsOne;

        Live() {
            super(null, new TransactionTemplate(), null);
        }

        @Override
        public List<Ranked> content(EmbeddingSpace space, float[] query, Collection<UUID> projects, int limit) {
            depth = limit;
            return ranked(1, Math.min(6, limit));
        }

        @Override
        public List<QuestionHit> questions(EmbeddingSpace space, float[] query, Collection<UUID> projects, int chunks,
                                           int rows, int maxQuestions, @Nullable String excludeSha256) {
            return List.of();
        }

        @Override
        public List<Ranked> keyword(String query, List<String> codes, Collection<UUID> projects, int limit) {
            depth = limit;
            return ranked(1, 2);
        }

        @Override
        public List<Ranked> contentWithin(EmbeddingSpace space, float[] query, Collection<UUID> projects,
                                          Collection<UUID> documents, int limit) {
            scopes.add(documents);
            return ranked(9, 9);
        }

        @Override
        public List<QuestionHit> questionsWithin(EmbeddingSpace space, float[] query, Collection<UUID> projects,
                                                 Collection<UUID> documents, int chunks, int maxQuestions,
                                                 @Nullable String excludeSha256) {
            return List.of(new QuestionHit(chunk(9), 0.05, 1, "question 9"));
        }

        @Override
        public List<Ranked> keywordWithin(String query, List<String> codes, Collection<UUID> projects,
                                          Collection<UUID> documents, int limit) {
            scopes.add(documents);
            return ranked(9, 9);
        }

        /** The glossary finds chunk 9. */
        @Override
        public List<Ranked> keywordWithTerms(String query, List<String> codes, Collection<UUID> projects,
                                             @Nullable Collection<UUID> documents, int limit, List<Glossary.Term> terms) {
            return ranked(9, 9);
        }

        @Override
        public Map<UUID, ChunkDetail> details(Collection<UUID> chunkIds) {
            Map<UUID, ChunkDetail> details = new HashMap<>();
            for (UUID id : chunkIds) {
                long n = id.getLeastSignificantBits();
                UUID document = n == 9 ? DOC_520 : n % 2 == 1 ? DOC_579 : OTHER;
                String name = n == 9 ? "520.pdf" : n % 2 == 1 ? "579.pdf" : "other.pdf";
                details.put(id, new ChunkDetail(id, document, name, PROJECT, 1, "TEXT", "", List.of("p" + n), "", "text " + (n == sameAsOne ? 1 : n)));
            }
            return details;
        }

        @Override
        public Map<UUID, List<ChunkImage>> images(Collection<UUID> chunkIds) {
            return Map.of();
        }

        @Override
        public List<String> chunkerVersions(Collection<UUID> projects) {
            return List.of("1");
        }
    }

    private static final class Facets extends SearchFacets {

        int reads;

        Facets() {
            super(null);
        }

        @Override
        Known known(Collection<UUID> projects) {
            reads++;
            return new Known(List.of(
                    new Row(DOC_520, "520.pdf", FacetKind.MAKE, "Peterbilt", List.of(), FacetStatus.PROPOSED),
                    new Row(DOC_520, "520.pdf", FacetKind.MODEL, "520", List.of(), FacetStatus.PROPOSED),
                    new Row(DOC_579, "579.pdf", FacetKind.MAKE, "Peterbilt", List.of(), FacetStatus.CONFIRMED),
                    new Row(DOC_579, "579.pdf", FacetKind.MODEL, "579", List.of(), FacetStatus.CONFIRMED),
                    new Row(OTHER, "other.pdf", null, null, List.of(), null)));
        }
    }

    private static final class Terms extends SearchGlossary {

        int reads;

        Terms() {
            super(null);
        }

        @Override
        List<Glossary.Term> terms(Collection<UUID> projects) {
            reads++;
            return List.of(new Glossary.Term("DPF", List.of("Diesel Particulate Filter")));
        }
    }

    /** Scores the passage that holds {@code best} 0.9 and every other 0.1. */
    private static final class Reranker extends RerankService {

        final List<List<String>> passages = new ArrayList<>();
        String best = "text 1";
        boolean on = true;
        boolean down;
        boolean meaningless;

        Reranker() {
            super(new RerankProperties(false, null, "test-reranker", null, 4, Duration.ofSeconds(1), Duration.ofSeconds(1),
                    Duration.ofSeconds(1), Duration.ofSeconds(1)), null);
        }

        @Override
        public boolean enabled() {
            return on;
        }

        @Override
        public Optional<List<Double>> scoreForSearch(String query, List<String> texts) {
            return down ? Optional.empty() : Optional.of(scoreForEvaluation(query, texts));
        }

        @Override
        public List<Double> scoreForEvaluation(String query, List<String> texts) {
            passages.add(texts);
            return texts.stream().map(t -> t.contains(best) ? 0.9 : 0.1).toList();
        }

        @Override
        public RerankProbe requireForEvaluation() {
            if (meaningless) {
                throw new IllegalStateException("does not tell a right passage from a wrong one");
            }
            return new RerankProbe(1, 0);
        }
    }

    private static final class Spaces extends EmbeddingSpaceService {

        Spaces() {
            super(null, null, null, null, null, null, null);
        }

        @Override
        public Optional<EmbeddingSpace> activeSpace() {
            return Optional.of(SPACE);
        }

        @Override
        public EmbeddingSpec configuredSpec() {
            return SPACE.spec();
        }
    }

    private static final class Embeddings extends EmbeddingService {

        int calls;

        Embeddings() {
            super(null, null);
        }

        @Override
        public float[] embedQuery(QuerySpec spec, String query) {
            calls++;
            return new float[]{1, 0, 0};
        }
    }

    private static final class Instructions extends ProjectQueryInstructionRepository {

        Instructions() {
            super(null);
        }

        @Override
        public boolean projectActive(UUID projectId) {
            return true;
        }

        @Override
        public Optional<InstructionRow> current(UUID projectId) {
            return Optional.of(new InstructionRow(new UUID(3, 1), projectId, "Find the passage", "c".repeat(64),
                    Instant.EPOCH, null));
        }
    }
}
