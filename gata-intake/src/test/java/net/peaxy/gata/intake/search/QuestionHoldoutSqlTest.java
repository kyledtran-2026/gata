package net.peaxy.gata.intake.search;

import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The shape of the two question statements. What they return is checked against Postgres; here,
 * that the holdout cannot change the index plan: both share one scan, word for word, and only the
 * holdout reads questions before the reduction.
 */
class QuestionHoldoutSqlTest {

    private final EmbeddingSpace space = mock(EmbeddingSpace.class);

    @BeforeEach
    void aSpace() {
        when(space.id()).thenReturn((short) 3);
        when(space.searchCast()).thenReturn("halfvec(1024)");
    }

    @Test
    void bothStatementsShareTheIndexScan() {
        String scan = ChunkSearchRepository.questionHits(space);

        assertThat(ChunkSearchRepository.questionSql(space)).startsWith(scan);
        assertThat(ChunkSearchRepository.questionHoldoutSql(space)).startsWith(scan);
        assertThat(scan).contains("WHERE e.space_id = 3 AND e.active AND e.variant = 'QUESTION'")
                .contains("e.embedding::halfvec(1024) <=> CAST(:query AS halfvec(1024))")
                .doesNotContain("gata_chunk_questions");
    }

    @Test
    void onlyTheHoldoutComparesHashesAndItDoesSoBeforeTheReduction() {
        String plain = ChunkSearchRepository.questionSql(space);
        String holdout = ChunkSearchRepository.questionHoldoutSql(space);

        assertThat(plain).doesNotContain(":exclude");
        assertThat(holdout).containsOnlyOnce(":exclude");
        // The filter sits in best, ahead of DISTINCT ON, so a held-out question cannot be a chunk's closest.
        String best = holdout.substring(holdout.indexOf("best AS"), holdout.indexOf("SELECT chunk_id, variant_no"));
        assertThat(best).contains("DISTINCT ON (h.chunk_id)")
                .contains("q.question_sha256 IS DISTINCT FROM CAST(:exclude AS char(64))");
    }
}
