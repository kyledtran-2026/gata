package local.kdt.gata.embedding.space;

import local.kdt.gata.embedding.EmbeddingSpec;
import local.kdt.gata.embedding.QuerySpec;
import local.kdt.gata.embedding.token.TokenCounter;
import org.jspecify.annotations.Nullable;

import java.time.Instant;

/**
 * A row of gata_embedding_spaces: an {@link EmbeddingSpec} (what its vectors are) with its query
 * template, canary instruction, limits, index settings, and status.
 *
 * <p>Also writes the SQL that depends on the space. The id and dimension go into the SQL text as
 * literals, never as bound parameters: a partial index ({@code WHERE space_id = 1 AND active}) is
 * only used when the planner can see the value, and a prepared statement's generic plan cannot,
 * so a bound {@code space_id} turns every search into a scan of the whole space. The values come
 * from GATA's own table (a smallint and an int), so writing them into SQL is safe.
 */
public record EmbeddingSpace(short id, String name, EmbeddingSpec spec, String queryTemplate, String canaryInstruction,
                             int maxInputTokens, int specialTokens, IndexPrecision indexPrecision, int hnswM,
                             int hnswEfConstruction, double minCanaryCosine, SpaceStatus status, Instant created,
                             @Nullable Instant activatedAt, @Nullable Instant retiredAt) {

    public enum SpaceStatus { BUILDING, ACTIVE, RETIRED }

    /**
     * Type the HNSW index casts to. {@code halfvec} halves the index's memory with no measurable
     * loss for cosine search, so it is the default at every dimension it supports.
     */
    public enum IndexPrecision {
        HALFVEC("halfvec", "halfvec_cosine_ops", 4000),
        VECTOR("vector", "vector_cosine_ops", 2000);

        private final String sqlType;
        private final String opsClass;
        private final int maxDimension;

        IndexPrecision(String sqlType, String opsClass, int maxDimension) {
            this.sqlType = sqlType;
            this.opsClass = opsClass;
            this.maxDimension = maxDimension;
        }

        public String sqlType() {
            return sqlType;
        }

        public int maxDimension() {
            return maxDimension;
        }

        public static IndexPrecision ofSql(String value) {
            for (IndexPrecision p : values()) {
                if (p.sqlType.equals(value)) {
                    return p;
                }
            }
            throw new IllegalArgumentException("Unknown index precision " + value);
        }

        /** The precision a new space gets: halfvec when the dimension allows it. */
        public static IndexPrecision forDimension(int dimension) {
            if (dimension <= HALFVEC.maxDimension) {
                return HALFVEC;
            }
            throw new IllegalArgumentException("A space of " + dimension + " dimensions cannot be indexed: pgvector"
                    + " indexes at most " + HALFVEC.maxDimension + " (halfvec)");
        }
    }

    public String fingerprint() {
        return spec.fingerprint();
    }

    public boolean isActive() {
        return status == SpaceStatus.ACTIVE;
    }

    /** The space's canary queries are built with this, never with a project's instruction. */
    public QuerySpec canaryQuerySpec() {
        return new QuerySpec(queryTemplate, canaryInstruction);
    }

    /** Query format for a project's instruction in this space. */
    public QuerySpec querySpec(String instruction) {
        return new QuerySpec(queryTemplate, instruction);
    }

    /**
     * Tokens a chunk's embedded text may have: the model's limit, less the special tokens it adds
     * and the document template's own text.
     */
    public int budget(TokenCounter tokens) {
        String templateText = spec.documentTemplate().replace(EmbeddingSpec.TEXT, "");
        return maxInputTokens - specialTokens - tokens.count(templateText);
    }

    public String indexName() {
        return "gata_chunk_embeddings_s" + id + "_hnsw";
    }

    /** {@code halfvec(1024)}: the cast every search of this space must use, exactly as the index does. */
    public String searchCast() {
        return indexPrecision.sqlType + "(" + spec.dimension() + ")";
    }

    /**
     * Builds the space's partial HNSW index. CONCURRENTLY, so step 70 can keep writing vectors of
     * other spaces while it builds; it must therefore run outside a transaction.
     */
    public String createIndexSql() {
        return """
                CREATE INDEX CONCURRENTLY IF NOT EXISTS %s
                    ON gata_chunk_embeddings USING hnsw ((embedding::%s) %s)
                    WITH (m = %d, ef_construction = %d)
                    WHERE space_id = %d AND active""".formatted(indexName(), searchCast(), indexPrecision.opsClass,
                hnswM, hnswEfConstruction, id);
    }

    public String dropIndexSql() {
        return "DROP INDEX CONCURRENTLY IF EXISTS " + indexName();
    }
}
