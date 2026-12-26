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
import net.peaxy.gata.intake.search.SearchService.Query;
import net.peaxy.gata.intake.search.SearchService.QueryVectors;
import net.peaxy.gata.intake.search.SearchService.Retrieval;
import net.peaxy.gata.intake.search.SearchService.SearchResult;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A search that names a baseline. The live index's repository is null here, so a baseline search
 * that touched it would fail.
 */
class SearchCorpusTest {

    private static final UUID PROJECT = new UUID(0, 1);
    private static final UUID A = new UUID(1, 1);
    private static final UUID B = new UUID(1, 2);
    private static final Gap GAP = new Gap(PROJECT, "b.pdf", "Not built");
    private static final EmbeddingSpace SPACE = space();

    private final Baselines baselines = new Baselines();
    private final Embeddings embeddings = new Embeddings();
    private final SearchService search = new SearchService(null, baselines, new Spaces(), embeddings, null,
            new Instructions(), new SearchProperties(100, "off", 60, 10, 100, 3, 0.9, 5, 0, false, false), null, null, null);

    @Test
    void aBaselineIsRankedWithoutQuestionsWhateverTheRequestAsked() {
        SearchResult r = search.search(new Query("torque", List.of(PROJECT), SearchMode.HYBRID, 2, 0.9, 20), Corpus.SIMPLE);

        assertEquals(Corpus.SIMPLE, r.corpus());
        assertEquals(BaselineLevel.SIMPLE, baselines.level);
        assertEquals(6, baselines.candidates, "fusion reads 3 candidates per result, as for the live index");
        assertEquals(List.of(B, A), r.hits().stream().map(SearchHit::chunkId).toList(), "B is in both lists");
        assertEquals(0.0, r.questionWeight());
        assertEquals(0, r.maxQuestions());
        assertEquals("TEXT", r.hits().getFirst().kind());
        assertEquals(List.of(), r.hits().getFirst().images());
        assertEquals(List.of(GAP), r.baselineGaps());
        assertEquals(1, embeddings.calls);
    }

    @Test
    void vectorKeepsTheCosineDistanceAsItsScore() {
        SearchResult r = search.search(new Query("torque", List.of(PROJECT), SearchMode.VECTOR, 2, 0.9, 20),
                Corpus.STRUCTURE);

        assertEquals(2, baselines.candidates, "one list needs no more than the results");
        assertEquals(0.1, r.hits().getFirst().score());
    }

    @Test
    void keywordNeedsNoVectorAndNoSpace() {
        SearchResult r = search.search(new Query("torque", List.of(PROJECT), SearchMode.KEYWORD, 2, 0.9, 20), Corpus.SIMPLE);

        assertNull(r.space());
        assertNull(baselines.query);
        assertEquals(0, embeddings.calls);
        assertEquals(List.of(B), r.hits().stream().map(SearchHit::chunkId).toList());
    }

    @Test
    void anUnbuiltBaselineIsRefusedBeforeTheQueryIsEmbedded() {
        baselines.built = false;

        assertThrows(SearchException.NotBuilt.class, () -> search.search(
                new Query("torque", List.of(PROJECT), SearchMode.HYBRID, 2, 0.9, 20), Corpus.SIMPLE));
        assertEquals(0, embeddings.calls);
    }

    @Test
    void onlyTheBaselinesHaveALevel() {
        assertNull(Corpus.ENRICHED.level());
        for (BaselineLevel level : BaselineLevel.values()) {
            assertEquals(level, Corpus.valueOf(level.name()).level());
        }
    }

    // ---------------------------------------------------------------- parts

    private static EmbeddingSpace space() {
        EmbeddingSpec spec = EmbeddingSpec.of("test/model", "a".repeat(40), 3, EmbeddingSpec.Pooling.LAST_TOKEN, true,
                EmbeddingSpec.TEXT, "b".repeat(64));
        return new EmbeddingSpace((short) 1, spec.name(), spec, "{instruction}{query}", "Find it", 8192, 1,
                EmbeddingSpace.IndexPrecision.HALFVEC, 16, 64, 0.999, EmbeddingSpace.SpaceStatus.ACTIVE, Instant.EPOCH,
                Instant.EPOCH, null);
    }

    /** Content finds A then B, keywords find B. */
    private static final class Baselines extends BaselineSearch {

        boolean built = true;
        BaselineLevel level;
        int candidates;
        QueryVectors query;

        Baselines() {
            super(null, null);
        }

        @Override
        List<Gap> gaps(List<UUID> projects, BaselineLevel level, SearchMode mode) {
            if (!built) {
                throw new SearchException.NotBuilt(PROJECT, level);
            }
            return List.of(GAP);
        }

        @Override
        Retrieval retrieve(String text, List<UUID> projects, SearchMode mode, int candidates, BaselineLevel level,
                           @Nullable QueryVectors query) {
            this.level = level;
            this.candidates = candidates;
            this.query = query;
            return new Retrieval(SPACE, List.of(), List.of(),
                    query == null ? List.of() : List.of(new Ranked(A, 0.1), new Ranked(B, 0.2)), List.of(),
                    mode == SearchMode.VECTOR ? List.of() : List.of(new Ranked(B, 1.5)));
        }

        @Override
        Map<UUID, ChunkDetail> details(Collection<UUID> chunkIds) {
            Map<UUID, ChunkDetail> details = new HashMap<>();
            chunkIds.forEach(id -> details.put(id, new ChunkDetail(id, new UUID(2, 1), "a.pdf", PROJECT, 1,
                    BaselineSearchRepository.KIND, "", List.of("4-6"), "a.pdf", "text")));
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
        public Optional<InstructionRow> current(UUID projectId) {
            return Optional.of(new InstructionRow(new UUID(3, 1), projectId, "Find the passage", "c".repeat(64),
                    Instant.EPOCH, null));
        }
    }
}
