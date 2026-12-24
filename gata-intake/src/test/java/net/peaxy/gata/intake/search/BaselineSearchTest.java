package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.search.Ranked;
import net.peaxy.gata.core.search.SearchMode;
import net.peaxy.gata.intake.baseline.BaselineLevel;
import net.peaxy.gata.intake.baseline.BaselineStatus;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.search.BaselineSearch.Gap;
import net.peaxy.gata.intake.search.SearchService.QueryVector;
import net.peaxy.gata.intake.search.SearchService.QueryVectors;
import net.peaxy.gata.intake.search.SearchService.Retrieval;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.peaxy.gata.intake.baseline.BaselineLevel.SIMPLE;
import static net.peaxy.gata.intake.baseline.BaselineLevel.STRUCTURE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which documents a baseline lacks, when it cannot be searched at all, and which lists a mode reads. */
class BaselineSearchTest {

    private static final UUID PROJECT = new UUID(0, 1);
    private static final UUID OTHER = new UUID(0, 2);
    private static final UUID A = new UUID(1, 1);
    private static final UUID B = new UUID(1, 2);

    // ---------------------------------------------------------------- gaps

    @Test
    void aCurrentBaselineHasNoGaps() {
        assertEquals(List.of(), BaselineSearch.gaps(status(run("a.pdf", null, built(1, null))), SIMPLE, SearchMode.HYBRID));
    }

    @Test
    void missingStaleAndUnbuildableDocumentsAreNamedWithTheReason() {
        BaselineStatus status = status(
                run("a.pdf", null, built(1, null)),
                run("b.pdf", null, missing()),
                run("c.pdf", null, built(1, "The run was refreshed after the build")),
                run("d.png", "An uploaded image has no parsed text", missing()));

        assertEquals(List.of(new Gap(PROJECT, "b.pdf", "Not built"),
                        new Gap(PROJECT, "c.pdf", "The run was refreshed after the build"),
                        new Gap(PROJECT, "d.png", "An uploaded image has no parsed text")),
                BaselineSearch.gaps(status, SIMPLE, SearchMode.VECTOR));
    }

    @Test
    void aBaselineWithNothingToSearchIsRefused() {
        SearchException.NotBuilt e = assertThrows(SearchException.NotBuilt.class,
                () -> BaselineSearch.gaps(status(run("a.pdf", null, missing())), SIMPLE, SearchMode.HYBRID));
        assertTrue(e.getMessage().contains("/projects/" + PROJECT + "/baseline?levels=SIMPLE"));
    }

    @Test
    void vectorsOfAnotherSpaceCannotBeSearchedButWordsCan() {
        BaselineStatus status = status(run("a.pdf", null, built(2, "Built in embedding space 2")));

        assertThrows(SearchException.NotBuilt.class, () -> BaselineSearch.gaps(status, SIMPLE, SearchMode.VECTOR));
        assertEquals(1, BaselineSearch.gaps(status, SIMPLE, SearchMode.KEYWORD).size());
    }

    @Test
    void aProjectWithoutDocumentsIsEmptyNotUnbuilt() {
        assertEquals(List.of(), BaselineSearch.gaps(status(), SIMPLE, SearchMode.HYBRID));
    }

    // ---------------------------------------------------------------- lists

    @Test
    void eachModeReadsOnlyItsListsOfTheNamedLevel() {
        Rows rows = new Rows();
        BaselineSearch search = new BaselineSearch(rows, null);
        QueryVectors query = new QueryVectors(null, List.of(), List.of(new QueryVector(new float[]{1}, List.of(PROJECT))));

        Retrieval vector = search.retrieve("torque", List.of(PROJECT), SearchMode.VECTOR, 5, SIMPLE, query);
        assertEquals(List.of("content SIMPLE [" + PROJECT + "] 5"), rows.calls);
        assertEquals(List.of(), vector.keyword());

        rows.calls.clear();
        Retrieval keyword = search.retrieve("torque", List.of(PROJECT), SearchMode.KEYWORD, 5, STRUCTURE, null);
        assertEquals(List.of("keyword STRUCTURE [" + PROJECT + "] 5"), rows.calls);
        assertEquals(List.of(), keyword.content());

        rows.calls.clear();
        Retrieval hybrid = search.retrieve("torque", List.of(PROJECT), SearchMode.HYBRID, 5, SIMPLE, query);
        assertEquals(2, rows.calls.size());
        assertEquals(List.of(), hybrid.questions(), "a baseline never searches questions");
    }

    @Test
    void projectsWithTheirOwnInstructionsAreMergedByDistance() {
        Rows rows = new Rows();
        QueryVectors query = new QueryVectors(null, List.of(), List.of(
                new QueryVector(new float[]{1}, List.of(PROJECT)), new QueryVector(new float[]{2}, List.of(OTHER))));

        Retrieval r = new BaselineSearch(rows, null)
                .retrieve("torque", List.of(PROJECT, OTHER), SearchMode.VECTOR, 5, SIMPLE, query);

        assertEquals(List.of(B, A), r.content().stream().map(Ranked::chunkId).toList(), "OTHER's chunk is closer");
    }

    // ---------------------------------------------------------------- fixtures

    private static BaselineStatus status(BaselineStatus.Run... runs) {
        return new BaselineStatus(PROJECT, false, (short) 1, null, List.of(runs));
    }

    private static BaselineStatus.Run run(String document, @Nullable String note, BaselineStatus.Level simple) {
        return new BaselineStatus.Run(UUID.randomUUID(), document, UUID.randomUUID(), note,
                Map.of(SIMPLE, simple, STRUCTURE, missing()));
    }

    private static BaselineStatus.Level built(int space, @Nullable String staleReason) {
        return new BaselineStatus.Level(true, staleReason != null, staleReason, Instant.EPOCH, 3, "1", Map.of(), (short) space);
    }

    private static BaselineStatus.Level missing() {
        return new BaselineStatus.Level(false, false, null, null, null, null, null, null);
    }

    /** PROJECT holds chunk A at distance 0.3, OTHER chunk B at 0.1. */
    private static final class Rows extends BaselineSearchRepository {

        final List<String> calls = new ArrayList<>();

        Rows() {
            super(null);
        }

        @Override
        public List<Ranked> content(EmbeddingSpace space, float[] query, Collection<UUID> projects, BaselineLevel level,
                                    int limit) {
            calls.add("content " + level + " " + projects + " " + limit);
            return List.of(projects.contains(PROJECT) ? new Ranked(A, 0.3) : new Ranked(B, 0.1));
        }

        @Override
        public List<Ranked> keyword(String query, List<String> codes, Collection<UUID> projects, BaselineLevel level,
                                    int limit) {
            calls.add("keyword " + level + " " + projects + " " + limit);
            return List.of(new Ranked(A, 1.2));
        }
    }
}
