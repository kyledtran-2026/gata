package local.kdt.gata.search;

import local.kdt.gata.embedding.Vectors;
import local.kdt.gata.embedding.space.EmbeddingSpace;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Array;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The two retrievals over active chunks, and the chunk details for their results.
 * <p>
 * Lists of ids and patterns are bound as one Postgres array literal ({@code {"a","b"}}) and cast in
 * SQL. A single string parameter is never expanded by the named-parameter parser the way a
 * collection is, and as a constant the planner can match the patterns against the trigram index.
 */
@Repository
public class ChunkSearchRepository {

    /** A ranked id with the retrieval's own score. */
    public record Ranked(UUID chunkId, double score) {
    }

    /** What a result shows of its chunk. */
    public record ChunkDetail(UUID chunkId, UUID documentId, String document, UUID projectId, int ordinal, String kind,
                              String sectionPath, List<String> pageLabels, String header, String text) {
    }

    /** Each code found in a chunk's text adds this much to its ts_rank_cd score (which is mostly below 1). */
    static final double CODE_WEIGHT = 1.0;

    private final JdbcClient jdbc;
    private final TransactionTemplate readOnly;
    private final SearchProperties props;
    /** Vector SQL per space: the space id and cast are literals, so it is built once per space. */
    private final Map<Short, String> vectorSql = new ConcurrentHashMap<>();

    public ChunkSearchRepository(JdbcClient jdbc, TransactionTemplate tx, SearchProperties props) {
        this.jdbc = jdbc;
        this.props = props;
        this.readOnly = new TransactionTemplate(tx.getTransactionManager());
        this.readOnly.setReadOnly(true);
        this.readOnly.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * The nearest active vectors of the space, in the given projects, closest first.
     * <p>
     * The space id and the cast are literals in the SQL: with a bound space id the planner's generic
     * plan cannot match the partial index ({@code WHERE space_id = N AND active}), and with a bound
     * dimension the expression would not be the indexed {@code embedding::halfvec(1024)}. Both come
     * from the space row, never from a request.
     * <p>
     * It runs in its own read-only transaction so {@code SET LOCAL}-style settings (set_config with
     * is_local) end with it and never leak to a pooled connection. ef_search is the candidate list
     * the index walks; iterative scan lets the index keep walking when the project filter removes
     * candidates, which needs the outer ORDER BY because relaxed_order may return them slightly out
     * of order. A chunk with several vectors (question variants) appears once, at its best distance.
     */
    public List<Ranked> vector(EmbeddingSpace space, float[] query, Collection<UUID> projects, int limit) {
        String sql = vectorSql.computeIfAbsent(space.id(), id -> vectorSql(space));
        return readOnly.execute(status -> {
            jdbc.sql("SELECT set_config('hnsw.ef_search', :value, true)")
                    .param("value", Integer.toString(Math.max(props.efSearch(), limit)))
                    .query(String.class).single();
            if (!"off".equals(props.iterativeScan())) {
                jdbc.sql("SELECT set_config('hnsw.iterative_scan', :value, true)")
                        .param("value", props.iterativeScan())
                        .query(String.class).single();
            }
            return jdbc.sql(sql)
                    .param("query", Vectors.literal(query))
                    .param("projects", ids(projects))
                    .param("limit", limit)
                    .query((rs, n) -> new Ranked(rs.getObject("chunk_id", UUID.class), rs.getDouble("distance")))
                    .list();
        });
    }

    static String vectorSql(EmbeddingSpace space) {
        String cast = space.searchCast();
        return """
                WITH hits AS MATERIALIZED (
                    SELECT e.chunk_id, e.embedding::%1$s <=> CAST(:query AS %1$s) AS distance
                    FROM gata_chunk_embeddings e
                    WHERE e.space_id = %2$d AND e.active
                      AND e.project_id = ANY (CAST(:projects AS uuid[]))
                    ORDER BY e.embedding::%1$s <=> CAST(:query AS %1$s)
                    LIMIT :limit
                )
                SELECT chunk_id, min(distance) AS distance
                FROM hits
                GROUP BY chunk_id
                ORDER BY distance, chunk_id
                """.formatted(cast, space.id());
    }

    /**
     * Active chunks matching the words of the query or containing one of its codes, best first.
     * <p>
     * Words: websearch_to_tsquery reads what people type ("quoted phrase", or, -not) without ever
     * failing on syntax, against the tsv column (header and text, English stemming, GIN index).
     * ts_rank_cd normalization 32 maps the rank into [0, 1) so long chunks do not win by length.
     * <p>
     * Codes: the English parser cuts "MS51957-28" into pieces that match other part numbers too,
     * so each code is also looked up as a case-insensitive substring through the trigram index, and
     * every code a chunk contains adds {@link #CODE_WEIGHT}: an exact part number outranks prose.
     */
    public List<Ranked> keyword(String query, List<String> codes, Collection<UUID> projects, int limit) {
        String patterns = arrayLiteral(codes.stream().map(QueryCodes::likePattern).toList());
        return jdbc.sql("""
                        WITH q AS (SELECT websearch_to_tsquery('english', :query) AS tsq)
                        SELECT c.id,
                               ts_rank_cd(c.tsv, q.tsq, 32)
                                 + :codeWeight * (SELECT count(*) FROM unnest(CAST(:patterns AS text[])) p
                                                  WHERE c.text ILIKE p) AS score
                        FROM gata_chunks c, q
                        WHERE c.active
                          AND c.project_id = ANY (CAST(:projects AS uuid[]))
                          AND (c.tsv @@ q.tsq OR c.text ILIKE ANY (CAST(:patterns AS text[])))
                        ORDER BY score DESC, c.id
                        LIMIT :limit
                        """)
                .param("query", query)
                .param("codeWeight", CODE_WEIGHT)
                .param("patterns", patterns)
                .param("projects", ids(projects))
                .param("limit", limit)
                .query((rs, n) -> new Ranked(rs.getObject("id", UUID.class), rs.getDouble("score")))
                .list();
    }

    /** Details of the given chunks, by id; ids no longer present are absent. */
    public Map<UUID, ChunkDetail> details(Collection<UUID> chunkIds) {
        if (chunkIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, ChunkDetail> details = new HashMap<>();
        jdbc.sql("""
                        SELECT c.id, c.document_id, d.original_filename, c.project_id, c.ordinal, c.kind,
                               c.section_path, c.page_labels, c.header, c.text
                        FROM gata_chunks c
                        JOIN gata_documents d ON d.id = c.document_id
                        WHERE c.id = ANY (CAST(:ids AS uuid[]))
                        """)
                .param("ids", ids(chunkIds))
                .query((rs, n) -> new ChunkDetail(rs.getObject("id", UUID.class), rs.getObject("document_id", UUID.class),
                        rs.getString("original_filename"), rs.getObject("project_id", UUID.class), rs.getInt("ordinal"),
                        rs.getString("kind"), rs.getString("section_path"), strings(rs.getArray("page_labels")),
                        rs.getString("header"), rs.getString("text")))
                .list()
                .forEach(d -> details.put(d.chunkId(), d));
        return details;
    }

    /** The chunker versions of the active chunks of the projects, for evaluation reports. */
    public List<String> chunkerVersions(Collection<UUID> projects) {
        return jdbc.sql("""
                        SELECT DISTINCT chunker_version FROM gata_chunks
                        WHERE active AND project_id = ANY (CAST(:projects AS uuid[]))
                        ORDER BY chunker_version
                        """)
                .param("projects", ids(projects))
                .query(String.class)
                .list();
    }

    private static String ids(Collection<UUID> ids) {
        return arrayLiteral(ids.stream().map(UUID::toString).toList());
    }

    /** A Postgres array literal; every element double-quoted, with backslash and quote escaped. */
    static String arrayLiteral(Collection<String> values) {
        StringBuilder b = new StringBuilder("{");
        for (String v : values) {
            if (b.length() > 1) {
                b.append(',');
            }
            b.append('"').append(v.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return b.append('}').toString();
    }

    private static List<String> strings(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
