package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.embedding.EmbeddingSpec;
import net.peaxy.gata.core.embedding.QuerySpec;
import net.peaxy.gata.core.search.Ranked;
import net.peaxy.gata.core.search.SearchMode;
import net.peaxy.gata.intake.baseline.BaselineLevel;
import net.peaxy.gata.intake.embedding.EmbeddingService;
import net.peaxy.gata.intake.embedding.instruction.ProjectQueryInstructionRepository;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import net.peaxy.gata.intake.search.BaselineSearch.Gap;
import net.peaxy.gata.intake.search.ChunkSearchRepository.ChunkDetail;
import net.peaxy.gata.intake.search.ChunkSearchRepository.QuestionHit;
import net.peaxy.gata.intake.search.EvaluationService.EvaluationReport;
import net.peaxy.gata.intake.search.EvaluationService.SettingSummary;
import net.peaxy.gata.intake.search.EvaluationSet.Expect;
import net.peaxy.gata.intake.search.EvaluationSet.Question;
import net.peaxy.gata.intake.search.SearchService.QueryVectors;
import net.peaxy.gata.intake.search.SearchService.Retrieval;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static net.peaxy.gata.intake.baseline.BaselineLevel.SIMPLE;
import static net.peaxy.gata.intake.baseline.BaselineLevel.STRUCTURE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An evaluation with baselines, through the real SearchService over fixed lists. Every index holds
 * the answer (page 6-11, section 6-4) at its own rank, after chunks of page 1-1:
 * SIMPLE third, STRUCTURE second, the live index first by section and second by page.
 */
class EvaluationBaselinesTest {

    private static final UUID PROJECT = new UUID(0, 1);
    private static final Gap GAP = new Gap(PROJECT, "photo.png", "An uploaded image has no parsed text");
    private static final EmbeddingSpace SPACE = space();
    private static final List<BaselineLevel> BOTH = List.of(SIMPLE, STRUCTURE);

    private final Live live = new Live();
    private final Baselines baselines = new Baselines();
    private final Embeddings embeddings = new Embeddings();
    private final EvaluationService evaluation = new EvaluationService(new SearchService(live, baselines, new Spaces(),
            embeddings, null, new Instructions(), new SearchProperties(100, "off", 60, 10, 100, 3, 0.9, 5, 0, false, false), null, null, null), live);

    @Test
    void everyLevelIsScoredInOneSummary() {
        EvaluationReport r = evaluation.evaluate(set(BOTH, List.of(SearchMode.VECTOR), question("a", pages("6-11"))));

        assertEquals(List.of("SIMPLE VECTOR", "STRUCTURE VECTOR", "VECTOR w0", "VECTOR w0.9 q10"), names(r.comparableSummary()));
        assertEquals(List.of("VECTOR w0", "VECTOR w0.9 q10"), names(r.summary()), "summary stays the live index's");
        assertEquals(Map.of("SIMPLE VECTOR", 3, "STRUCTURE VECTOR", 2, "VECTOR w0", 2, "VECTOR w0.9 q10", 1),
                r.questions().getFirst().comparableRank());
        assertEquals(r.questions().getFirst().firstRelevant(), r.questions().getFirst().comparableRank());
        assertEquals(List.of("a"), r.comparable());
        assertEquals(Map.of(SIMPLE, List.of(GAP), STRUCTURE, List.of(GAP)), r.context().baselineGaps());
        assertEquals(SIMPLE, r.comparableSummary().getFirst().setting().baseline());
        assertNull(r.summary().getFirst().setting().baseline());
        assertEquals("simple 1", r.questions().getFirst().top().get("SIMPLE VECTOR").getFirst().document());
    }

    @Test
    void withSimpleNoIndexIsGradedBySections() {
        Expect both = new Expect(List.of("6-11"), List.of("6-4"), null, null);

        EvaluationReport r = evaluation.evaluate(set(BOTH, List.of(SearchMode.VECTOR), question("a", both)));

        assertEquals(Integer.valueOf(1), r.questions().getFirst().firstRelevant().get("VECTOR w0"), "its first chunk is in the section");
        assertEquals(Integer.valueOf(2), r.questions().getFirst().comparableRank().get("VECTOR w0"), "but not on the page");
        assertEquals(1.0, r.summary().getFirst().scores().mrr());
        assertEquals(0.5, score(r, "VECTOR w0").mrr());
        assertEquals(0.3333, score(r, "SIMPLE VECTOR").mrr());
    }

    @Test
    void aQuestionGradedBySectionsAloneIsComparableOnlyWithoutSimple() {
        Expect section = new Expect(null, List.of("6-4"), null, List.of("simple 1", "live 1"));

        EvaluationReport with = evaluation.evaluate(set(BOTH, List.of(SearchMode.VECTOR),
                question("s", section), question("p", pages("6-11"))));
        assertEquals(List.of("p"), with.comparable());
        assertEquals(List.of("s"), with.notComparable());
        assertEquals(Map.of(), with.questions().getFirst().comparableRank());
        assertTrue(with.comparableSummary().stream().allMatch(s -> s.scores().questions() == 1), "one denominator");
        assertEquals(2, with.summary().getFirst().scores().questions());

        EvaluationReport without = evaluation.evaluate(set(List.of(STRUCTURE), List.of(SearchMode.VECTOR),
                question("s", new Expect(null, List.of("6-4"), null, null))));
        assertEquals(List.of("s"), without.comparable());
        assertEquals(Integer.valueOf(1), without.questions().getFirst().comparableRank().get("VECTOR w0"));
        assertEquals(Integer.valueOf(2), without.questions().getFirst().comparableRank().get("STRUCTURE VECTOR"));
    }

    @Test
    void eachQuestionIsEmbeddedOnceAndEveryIndexReadAlike() {
        evaluation.evaluate(set(BOTH, List.of(SearchMode.values()), question("a", pages("6-11")),
                question("b", pages("6-11"))));

        assertEquals(2, embeddings.calls, "one per question");
        assertEquals(4, baselines.queries.size(), "one per question and level");
        assertSame(live.vectors.getFirst(), baselines.queries.getFirst().vectors().getFirst().vector());
        assertTrue(baselines.depths.stream().allMatch(live.depth::equals), "the same candidate depth");
    }

    @Test
    void keywordAloneEmbedsNothing() {
        EvaluationReport r = evaluation.evaluate(set(List.of(SIMPLE), List.of(SearchMode.KEYWORD), question("a", pages("6-11"))));

        assertEquals(0, embeddings.calls);
        assertEquals(List.of("SIMPLE KEYWORD", "KEYWORD"), names(r.comparableSummary()));
    }

    @Test
    void anUnbuiltLevelIsRefusedBeforeTheFirstQuestion() {
        baselines.missing = STRUCTURE;

        SearchException.NotBuilt e = assertThrows(SearchException.NotBuilt.class, () -> evaluation.evaluate(
                set(BOTH, List.of(SearchMode.VECTOR), question("a", pages("6-11")))));
        assertTrue(e.getMessage().contains("levels=STRUCTURE"));
        assertEquals(0, embeddings.calls);
    }

    @Test
    void withoutBaselinesTheReportHasNoComparison() {
        for (List<BaselineLevel> none : Arrays.<List<BaselineLevel>>asList(null, List.of())) {
            EvaluationReport r = evaluation.evaluate(set(none, List.of(SearchMode.VECTOR), question("a", pages("6-11"))));

            assertEquals(List.of(), r.comparable());
            assertEquals(List.of(), r.notComparable());
            assertEquals(List.of(), r.comparableSummary());
            assertEquals(Map.of(), r.questions().getFirst().comparableRank());
            assertEquals(Map.of(), r.context().baselineGaps());
        }
        assertEquals(0, baselines.queries.size());
    }

    @Test
    void levelsAreDistinctAndNeverEmpty() {
        assertEquals(List.of(STRUCTURE, SIMPLE), EvaluationService.levels(List.of(STRUCTURE, SIMPLE, STRUCTURE)));
        assertThrows(SearchException.Invalid.class, () -> EvaluationService.levels(Arrays.asList(SIMPLE, null)));
    }

    // ---------------------------------------------------------------- fixtures

    private static EvaluationSet set(@Nullable List<BaselineLevel> levels, List<SearchMode> modes, Question... questions) {
        return new EvaluationSet(List.of(PROJECT), 10, modes, List.of(0.0, 0.9), List.of(10), List.of(questions), null,
                levels);
    }

    private static Question question(String id, Expect expect) {
        return new Question(id, "What is the torque?", null, expect);
    }

    private static Expect pages(String label) {
        return new Expect(List.of(label), null, null, null);
    }

    private static List<String> names(List<SettingSummary> summary) {
        return summary.stream().map(s -> s.setting().name()).toList();
    }

    private static ModeSummary score(EvaluationReport r, String name) {
        return r.comparableSummary().stream().filter(s -> s.setting().name().equals(name)).findFirst().orElseThrow().scores();
    }

    /** Chunk n (1 to 3) of an index. */
    private static UUID chunk(int index, int n) {
        return new UUID(index, n);
    }

    private static List<Ranked> ranked(int index) {
        return List.of(new Ranked(chunk(index, 1), 0.1), new Ranked(chunk(index, 2), 0.2), new Ranked(chunk(index, 3), 0.3));
    }

    private static ChunkDetail detail(UUID id, String document, String page, String section) {
        return new ChunkDetail(id, new UUID(9, 1), document, PROJECT, 1, "TEXT", section, List.of(page), "", "text");
    }

    private static EmbeddingSpace space() {
        EmbeddingSpec spec = EmbeddingSpec.of("test/model", "a".repeat(40), 3, EmbeddingSpec.Pooling.LAST_TOKEN, true,
                EmbeddingSpec.TEXT, "b".repeat(64));
        return new EmbeddingSpace((short) 1, spec.name(), spec, "{instruction}{query}", "Find it", 8192, 1,
                EmbeddingSpace.IndexPrecision.HALFVEC, 16, 64, 0.999, EmbeddingSpace.SpaceStatus.ACTIVE, Instant.EPOCH,
                Instant.EPOCH, null);
    }

    /** Chunk 1 is in the section on another page, chunk 2 on the page; a question finds chunk 2. */
    private static final class Live extends ChunkSearchRepository {

        final List<float[]> vectors = new ArrayList<>();
        Integer depth;

        Live() {
            super(null, new TransactionTemplate(), null);
        }

        @Override
        public List<Ranked> content(EmbeddingSpace space, float[] query, Collection<UUID> projects, int limit) {
            vectors.add(query);
            depth = limit;
            return ranked(3);
        }

        @Override
        public List<QuestionHit> questions(EmbeddingSpace space, float[] query, Collection<UUID> projects, int chunks,
                                           int rows, int maxQuestions, @Nullable String excludeSha256) {
            return List.of(new QuestionHit(chunk(3, 2), 0.05, 1, "torque?"));
        }

        @Override
        public List<Ranked> keyword(String query, List<String> codes, Collection<UUID> projects, int limit) {
            return List.of(new Ranked(chunk(3, 2), 1.0));
        }

        @Override
        public Map<UUID, ChunkDetail> details(Collection<UUID> chunkIds) {
            Map<UUID, ChunkDetail> details = new HashMap<>();
            for (UUID id : chunkIds) {
                assertEquals(3, id.getMostSignificantBits(), "a baseline chunk is not looked up in the live index");
                int n = (int) id.getLeastSignificantBits();
                details.put(id, detail(id, "live " + n, n == 2 ? "6-11" : "1-1", n == 1 ? "6-4 Drain plug" : "Other"));
            }
            return details;
        }

        @Override
        public List<String> chunkerVersions(Collection<UUID> projects) {
            return List.of("test");
        }
    }

    /** SIMPLE has the page third and no sections; STRUCTURE has page and section second. */
    private static final class Baselines extends BaselineSearch {

        final List<QueryVectors> queries = new ArrayList<>();
        final List<Integer> depths = new ArrayList<>();
        @Nullable BaselineLevel missing;

        Baselines() {
            super(null, null);
        }

        @Override
        List<Gap> gaps(List<UUID> projects, BaselineLevel level, SearchMode mode) {
            if (level == missing) {
                throw new SearchException.NotBuilt(PROJECT, level);
            }
            return List.of(GAP);
        }

        @Override
        Retrieval retrieve(String text, List<UUID> projects, SearchMode mode, int candidates, BaselineLevel level,
                           @Nullable QueryVectors query) {
            queries.add(query);
            depths.add(candidates);
            List<Ranked> found = ranked(level == SIMPLE ? 1 : 2);
            return new Retrieval(SPACE, List.of(), List.of(), query == null ? List.of() : found, List.of(),
                    mode == SearchMode.VECTOR ? List.of() : found);
        }

        @Override
        Map<UUID, ChunkDetail> details(Collection<UUID> chunkIds) {
            Map<UUID, ChunkDetail> details = new HashMap<>();
            for (UUID id : chunkIds) {
                boolean simple = id.getMostSignificantBits() == 1;
                int n = (int) id.getLeastSignificantBits();
                boolean answer = n == (simple ? 3 : 2);
                details.put(id, detail(id, (simple ? "simple " : "structure ") + n, answer ? "6-11" : "1-1",
                        answer && !simple ? "6-4 Drain plug" : ""));
            }
            return details;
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
            return Optional.of(new InstructionRow(new UUID(8, 1), projectId, "Find the passage", "c".repeat(64),
                    Instant.EPOCH, null));
        }
    }
}
