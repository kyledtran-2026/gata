package net.peaxy.gata.intake.embedding.space;

import net.peaxy.gata.intake.embedding.EmbeddingSpec;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace.Variant;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** The index SQL of a space: one partial index per variant, with every value a literal. */
class EmbeddingSpaceIndexTest {

    private static final EmbeddingSpace SPACE = new EmbeddingSpace((short) 3, "qwen3-emb-0.6b-d1024",
            EmbeddingSpec.of("Qwen/Qwen3-Embedding-0.6B", "rev1", 1024, EmbeddingSpec.Pooling.LAST_TOKEN, true,
                    "{text}", "a".repeat(64)),
            "Instruct: {instruction}\nQuery:{query}", "Given a question, retrieve passages that answer it", 8192, 1,
            EmbeddingSpace.IndexPrecision.HALFVEC, 16, 64, 0.999, EmbeddingSpace.SpaceStatus.ACTIVE, Instant.EPOCH,
            null, null);

    @Test
    void namesOneIndexPerVariant() {
        assertThat(SPACE.indexNames()).containsExactly(
                "gata_chunk_embeddings_s3_content_hnsw", "gata_chunk_embeddings_s3_question_hnsw");
        assertThat(SPACE.legacyIndexName()).isEqualTo("gata_chunk_embeddings_s3_hnsw");
    }

    @Test
    void eachIndexCoversOnlyItsVariant() {
        assertThat(SPACE.createIndexSql(Variant.CONTENT)).isEqualTo("""
                CREATE INDEX CONCURRENTLY IF NOT EXISTS gata_chunk_embeddings_s3_content_hnsw
                    ON gata_chunk_embeddings USING hnsw ((embedding::halfvec(1024)) halfvec_cosine_ops)
                    WITH (m = 16, ef_construction = 64)
                    WHERE space_id = 3 AND active AND variant = 'CONTENT'""");
        assertThat(SPACE.createIndexSql(Variant.QUESTION))
                .contains("gata_chunk_embeddings_s3_question_hnsw")
                .endsWith("WHERE space_id = 3 AND active AND variant = 'QUESTION'");
    }

    @Test
    void dropsAreConcurrentAndTolerateAMissingIndex() {
        assertThat(SPACE.dropIndexSql(Variant.QUESTION))
                .isEqualTo("DROP INDEX CONCURRENTLY IF EXISTS gata_chunk_embeddings_s3_question_hnsw");
        assertThat(SPACE.dropLegacyIndexSql()).isEqualTo("DROP INDEX CONCURRENTLY IF EXISTS gata_chunk_embeddings_s3_hnsw");
    }
}
