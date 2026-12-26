package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.embedding.EmbeddingSpec;
import net.peaxy.gata.core.embedding.QuerySpec;
import net.peaxy.gata.core.search.Ranked;
import net.peaxy.gata.core.search.SearchMode;
import net.peaxy.gata.intake.embedding.EmbeddingService;
import net.peaxy.gata.intake.embedding.instruction.ProjectQueryInstructionRepository;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpaceService;
import net.peaxy.gata.intake.search.ChunkSearchRepository.ChunkDetail;
import net.peaxy.gata.intake.search.EvaluationService.EvaluationReport;
import net.peaxy.gata.intake.search.EvaluationService.QuestionReport;
import net.peaxy.gata.intake.search.EvaluationSet.Expect;
import net.peaxy.gata.intake.search.EvaluationSet.Question;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Miss reasons through the real SearchService. The content list holds chunks 1 to 6 on pages p1 to
 * p6, from a.pdf except chunk 6, which is from b.pdf; k is 2, so chunks 3 to 6 are candidates that no
 * search returns.
 */
class EvaluationMissesTest {

    private static final UUID PROJECT = new UUID(0, 1);
    private static final EmbeddingSpace SPACE = space();
    private static final String VECTOR = "VECTOR w0";

    private final Live live = new Live();
    private final EvaluationService evaluation = new EvaluationService(new SearchService(live, null, new Spaces(),
            new Embeddings(), null, new Instructions(), new SearchProperties(100, "off", 60, 10, 100, 3, 0.9, 5, 0, false, false), null, null, null), live);

    @Test
    void candidatesBeyondKTellARankingMissFromAPassageMiss() {
        EvaluationReport r = evaluation.evaluate(new EvaluationSet(List.of(PROJECT), 2, List.of(SearchMode.VECTOR),
                List.of(0.0), List.of(10), List.of(
                question("first", "p1", "a.pdf"),
                question("deep", "p6", "b.pdf"),
                question("elsewhere", "p99", "a.pdf"),
                question("absent", "p99", "c.pdf"))));

        assertEquals(List.of(MissReason.NONE, MissReason.RANKING, MissReason.PASSAGE, MissReason.DOCUMENT),
                r.questions().stream().map(q -> q.missReason().get(VECTOR)).toList());
        QuestionReport deep = r.questions().get(1);
        assertEquals(Integer.valueOf(0), deep.firstRelevant().get(VECTOR), "not among the k results");
        assertEquals(Integer.valueOf(6), deep.candidateRank().get(VECTOR), "but among the candidates");
        assertEquals(Integer.valueOf(6), deep.documentRank().get(VECTOR));
        assertEquals(2, deep.top().get(VECTOR).size(), "the results shown stay within k");
        assertEquals(2, r.misses().getFirst().documentInTop3(), "a.pdf twice; b.pdf is sixth, c.pdf absent");
        assertEquals(4, r.misses().getFirst().documentQuestions());
    }

    @Test
    void aQuestionWithoutDocumentsHasNoDocumentRank() {
        EvaluationReport r = evaluation.evaluate(new EvaluationSet(List.of(PROJECT), 2, List.of(SearchMode.VECTOR),
                List.of(0.0), List.of(10),
                List.of(new Question("q", "What is the torque?", null, new Expect(List.of("p99"), null, null, null)))));

        assertTrue(r.questions().getFirst().documentRank().isEmpty());
        assertEquals(MissReason.PASSAGE, r.questions().getFirst().missReason().get(VECTOR));
        assertEquals(0, r.misses().getFirst().documentQuestions());
    }

    // ---------------------------------------------------------------- fixtures

    private static Question question(String id, String page, String document) {
        return new Question(id, "What is the torque?", null, new Expect(List.of(page), null, null, List.of(document)));
    }

    private static EmbeddingSpace space() {
        EmbeddingSpec spec = EmbeddingSpec.of("test/model", "a".repeat(40), 3, EmbeddingSpec.Pooling.LAST_TOKEN, true,
                EmbeddingSpec.TEXT, "b".repeat(64));
        return new EmbeddingSpace((short) 1, spec.name(), spec, "{instruction}{query}", "Find it", 8192, 1,
                EmbeddingSpace.IndexPrecision.HALFVEC, 16, 64, 0.999, EmbeddingSpace.SpaceStatus.ACTIVE, Instant.EPOCH,
                Instant.EPOCH, null);
    }

    private static final class Live extends ChunkSearchRepository {

        Live() {
            super(null, new TransactionTemplate(), null);
        }

        @Override
        public List<Ranked> content(EmbeddingSpace space, float[] query, Collection<UUID> projects, int limit) {
            assertEquals(6, limit, "k times gata.search.candidates");
            return IntStream.rangeClosed(1, 6).mapToObj(n -> new Ranked(new UUID(3, n), n / 10.0)).toList();
        }

        @Override
        public Map<UUID, ChunkDetail> details(Collection<UUID> chunkIds) {
            Map<UUID, ChunkDetail> details = new HashMap<>();
            for (UUID id : chunkIds) {
                long n = id.getLeastSignificantBits();
                details.put(id, new ChunkDetail(id, new UUID(9, 1), n == 6 ? "b.pdf" : "a.pdf", PROJECT, 1, "TEXT", "",
                        List.of("p" + n), "", "text"));
            }
            return details;
        }

        @Override
        public List<String> chunkerVersions(Collection<UUID> projects) {
            return List.of("test");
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

        Embeddings() {
            super(null, null);
        }

        @Override
        public float[] embedQuery(QuerySpec spec, String query) {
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
