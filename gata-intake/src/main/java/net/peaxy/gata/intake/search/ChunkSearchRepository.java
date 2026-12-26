package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.embedding.Vectors;
import net.peaxy.gata.core.search.Glossary;
import net.peaxy.gata.core.search.Ranked;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Array;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The three retrievals over active chunks (content vectors, question vectors, keywords), and the
 * chunk details and images for their results.
 * <p>
 * Lists of ids and patterns are bound as one Postgres array literal ({@code {"a","b"}}) and cast in
 * SQL. A single string parameter is never expanded by the named-parameter parser the way a
 * collection is, and as a constant the planner can match the patterns against the trigram index.
 */
@Repository
public class ChunkSearchRepository {

    /**
     * A chunk found through one of its generated questions.
     *
     * @param distance   cosine distance of its closest question to the query
     * @param questionNo that question's number (most likely first)
     * @param question   its text; null only if it was deleted between the two parts of the query
     */
    public record QuestionHit(UUID chunkId, double distance, int questionNo, @Nullable String question) {
    }

    /** What a result shows of its chunk. */
    public record ChunkDetail(UUID chunkId, UUID documentId, String document, UUID projectId, int ordinal, String kind,
                              String sectionPath, List<String> pageLabels, String header, String text) {
    }

    /**
     * Where an image's file is, for serving it.
     *
     * @param updated when the row last changed; part of the ETag, since a refresh of the run can
     *                replace the file under the same row id
     */
    public record ImageFile(String imageKey, Instant updated) {
    }

    /** The live chunks of the given projects, for {@link KeywordSearch}. */
    static final String KEYWORD_ROWS = """
            FROM gata_chunks c
            WHERE c.active AND c.project_id = ANY (CAST(:projects AS uuid[]))""";

    /** The same within some documents, reached through the index on their id. */
    static final String KEYWORD_ROWS_WITHIN = KEYWORD_ROWS + " AND c.document_id = ANY (CAST(:documents AS uuid[]))";

    /** pgvector's upper bound for hnsw.ef_search; a larger value is rejected. */
    static final int MAX_EF_SEARCH = 1000;

    private final JdbcClient jdbc;
    private final TransactionTemplate readOnly;
    private final SearchProperties props;
    /** Vector SQL per space and variant: the space id, variant, and cast are literals, so it is built once. */
    private final Map<String, String> vectorSql = new ConcurrentHashMap<>();

    public ChunkSearchRepository(JdbcClient jdbc, TransactionTemplate tx, SearchProperties props) {
        this.jdbc = jdbc;
        this.props = props;
        this.readOnly = new TransactionTemplate(tx.getTransactionManager());
        this.readOnly.setReadOnly(true);
        this.readOnly.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * The nearest active CONTENT vectors of the space, in the given projects, closest first.
     * <p>
     * The space id, the variant, and the cast are literals in the SQL: with a bound space id the
     * planner's generic plan cannot match the partial index ({@code WHERE space_id = N AND active AND
     * variant = 'CONTENT'}), and with a bound dimension the expression would not be the indexed
     * {@code embedding::halfvec(1024)}. All come from the space row, never from a request.
     * <p>
     * It runs in its own read-only transaction so {@code SET LOCAL}-style settings (set_config with
     * is_local) end with it and never leak to a pooled connection. ef_search is the candidate list
     * the index walks; iterative scan lets the index keep walking when the project filter removes
     * candidates, which needs the outer ORDER BY because relaxed_order may return them slightly out
     * of order.
     */
    public List<Ranked> content(EmbeddingSpace space, float[] query, Collection<UUID> projects, int limit) {
        String sql = vectorSql.computeIfAbsent(space.id() + "/CONTENT", key -> contentSql(space));
        return readOnly.execute(status -> {
            tune(limit);
            return jdbc.sql(sql)
                    .param("query", Vectors.literal(query))
                    .param("projects", ids(projects))
                    .param("limit", limit)
                    .query((rs, n) -> new Ranked(rs.getObject("chunk_id", UUID.class), rs.getDouble("distance")))
                    .list();
        });
    }

    /**
     * The chunks whose QUESTION vectors are nearest the query, each once at its closest question,
     * closest first, at most {@code chunks} of them.
     * <p>
     * A chunk has up to 20 questions, and a query near one of them is usually near several, so the
     * index is asked for {@code rows} vectors ({@code chunks × question-overfetch}) and they are
     * reduced to one per chunk afterwards; asking for {@code chunks} rows would return far fewer
     * chunks. Only questions numbered up to {@code maxQuestions} are searched, which is what a
     * release carrying the first N questions per chunk would find.
     * <p>
     * The question text is joined after the reduction, for the few rows returned, not for every
     * row the index walks. The same literal rules and transaction as {@link #content} apply.
     */
    public List<QuestionHit> questions(EmbeddingSpace space, float[] query, Collection<UUID> projects, int chunks,
                                       int rows, int maxQuestions) {
        return questions(space, query, projects, chunks, rows, maxQuestions, null);
    }

    /**
     * As {@link #questions(EmbeddingSpace, float[], Collection, int, int, int)}, leaving out every
     * stored question whose text has the SHA-256 {@code excludeSha256}: the holdout an evaluation
     * uses when its questions are themselves stored questions, which would otherwise find their own
     * vectors at distance 0. Null leaves nothing out and runs the search's own SQL.
     * <p>
     * The index scan is the same text as the search's ({@link #questionHits}), so its plan is the
     * same; only the reduction reads each hit's question to compare hashes. That is a primary-key
     * read per row the scan returned, which ordinary searches do not pay, hence two statements
     * rather than one with an optional filter. Dropping a handful of the overfetched rows leaves
     * enough to fill {@code chunks}.
     */
    public List<QuestionHit> questions(EmbeddingSpace space, float[] query, Collection<UUID> projects, int chunks,
                                       int rows, int maxQuestions, @Nullable String excludeSha256) {
        boolean holdout = excludeSha256 != null;
        String sql = holdout
                ? vectorSql.computeIfAbsent(space.id() + "/QUESTION/HOLDOUT", key -> questionHoldoutSql(space))
                : vectorSql.computeIfAbsent(space.id() + "/QUESTION", key -> questionSql(space));
        return readOnly.execute(status -> {
            tune(rows);
            JdbcClient.StatementSpec statement = jdbc.sql(sql)
                    .param("query", Vectors.literal(query))
                    .param("projects", ids(projects))
                    .param("maxQuestions", maxQuestions)
                    .param("rows", rows)
                    .param("chunks", chunks);
            if (holdout) {
                statement = statement.param("exclude", excludeSha256);
            }
            return statement
                    .query((rs, n) -> new QuestionHit(rs.getObject("chunk_id", UUID.class), rs.getDouble("distance"),
                            rs.getInt("variant_no"), rs.getString("question")))
                    .list();
        });
    }

    /**
     * As {@link #content}, within the given documents and exact: every vector of theirs is compared.
     * A few manuals hold thousands of vectors, while an index walk with so selective a filter would
     * pass most of the index before it had enough rows.
     */
    public List<Ranked> contentWithin(EmbeddingSpace space, float[] query, Collection<UUID> projects,
                                      Collection<UUID> documents, int limit) {
        return jdbc.sql(vectorSql.computeIfAbsent(space.id() + "/CONTENT/WITHIN", key -> contentWithinSql(space)))
                .param("query", Vectors.literal(query))
                .param("projects", ids(projects))
                .param("documents", ids(documents))
                .param("limit", limit)
                .query((rs, n) -> new Ranked(rs.getObject("chunk_id", UUID.class), rs.getDouble("distance")))
                .list();
    }

    /** As {@link #questions}, holdout included, within the given documents and exact. */
    public List<QuestionHit> questionsWithin(EmbeddingSpace space, float[] query, Collection<UUID> projects,
                                             Collection<UUID> documents, int chunks, int maxQuestions,
                                             @Nullable String excludeSha256) {
        boolean holdout = excludeSha256 != null;
        String sql = vectorSql.computeIfAbsent(space.id() + "/QUESTION/WITHIN" + (holdout ? "/HOLDOUT" : ""),
                key -> questionHitsWithin(space) + (holdout ? CLOSEST_QUESTION_HOLDOUT : CLOSEST_QUESTION));
        JdbcClient.StatementSpec statement = jdbc.sql(sql)
                .param("query", Vectors.literal(query))
                .param("projects", ids(projects))
                .param("documents", ids(documents))
                .param("maxQuestions", maxQuestions)
                .param("chunks", chunks);
        if (holdout) {
            statement = statement.param("exclude", excludeSha256);
        }
        return statement
                .query((rs, n) -> new QuestionHit(rs.getObject("chunk_id", UUID.class), rs.getDouble("distance"),
                        rs.getInt("variant_no"), rs.getString("question")))
                .list();
    }

    /** As {@link #keyword}, within the given documents; how rare a word is, is counted among theirs. */
    public List<Ranked> keywordWithin(String query, List<String> codes, Collection<UUID> projects,
                                      Collection<UUID> documents, int limit) {
        return KeywordSearch.of(query).run(jdbc, KEYWORD_ROWS_WITHIN,
                Map.of("projects", ids(projects), "documents", ids(documents)), codes, limit);
    }

    /** ef_search at least the rows asked for, within pgvector's bound; iterative scan as configured. */
    private void tune(int rows) {
        jdbc.sql("SELECT set_config('hnsw.ef_search', :value, true)")
                .param("value", Integer.toString(Math.min(MAX_EF_SEARCH, Math.max(props.efSearch(), rows))))
                .query(String.class).single();
        if (!"off".equals(props.iterativeScan())) {
            jdbc.sql("SELECT set_config('hnsw.iterative_scan', :value, true)")
                    .param("value", props.iterativeScan())
                    .query(String.class).single();
        }
    }

    static String contentSql(EmbeddingSpace space) {
        String cast = space.searchCast();
        return """
                WITH hits AS MATERIALIZED (
                    SELECT e.chunk_id, e.embedding::%1$s <=> CAST(:query AS %1$s) AS distance
                    FROM gata_chunk_embeddings e
                    WHERE e.space_id = %2$d AND e.active AND e.variant = 'CONTENT'
                      AND e.project_id = ANY (CAST(:projects AS uuid[]))
                    ORDER BY e.embedding::%1$s <=> CAST(:query AS %1$s)
                    LIMIT :limit
                )
                SELECT chunk_id, distance
                FROM hits
                ORDER BY distance, chunk_id
                """.formatted(cast, space.id());
    }

    /**
     * The chunks lead the join, because the document is theirs. The distance is computed in a
     * materialized part: ordered by the indexed expression, the planner could walk the HNSW index after
     * all and return what it happens to pass.
     */
    static String contentWithinSql(EmbeddingSpace space) {
        return """
                WITH hits AS MATERIALIZED (
                    SELECT e.chunk_id, e.embedding::%1$s <=> CAST(:query AS %1$s) AS distance
                    %2$s AND e.variant = 'CONTENT'
                )
                SELECT chunk_id, distance
                FROM hits
                ORDER BY distance, chunk_id
                LIMIT :limit
                """.formatted(space.searchCast(), embeddingsWithin(space));
    }

    /** Every question of the documents; the counterpart of {@link #questionHits} without the index. */
    static String questionHitsWithin(EmbeddingSpace space) {
        return """
                WITH hits AS MATERIALIZED (
                    SELECT e.chunk_id, e.variant_no, e.embedding::%1$s <=> CAST(:query AS %1$s) AS distance
                    %2$s AND e.variant = 'QUESTION'
                      AND e.variant_no <= :maxQuestions
                )""".formatted(space.searchCast(), embeddingsWithin(space));
    }

    private static String embeddingsWithin(EmbeddingSpace space) {
        return """
                FROM gata_chunks c
                    JOIN gata_chunk_embeddings e ON e.chunk_id = c.id AND e.space_id = %d AND e.active
                    WHERE c.active AND c.project_id = ANY (CAST(:projects AS uuid[]))
                      AND c.document_id = ANY (CAST(:documents AS uuid[]))""".formatted(space.id());
    }

    /**
     * The index scan of both question statements, materialized so the planner cannot push the
     * grouping (or the holdout's join) into it.
     */
    static String questionHits(EmbeddingSpace space) {
        String cast = space.searchCast();
        return """
                WITH hits AS MATERIALIZED (
                    SELECT e.chunk_id, e.variant_no, e.embedding::%1$s <=> CAST(:query AS %1$s) AS distance
                    FROM gata_chunk_embeddings e
                    WHERE e.space_id = %2$d AND e.active AND e.variant = 'QUESTION'
                      AND e.project_id = ANY (CAST(:projects AS uuid[]))
                      AND e.variant_no <= :maxQuestions
                    ORDER BY e.embedding::%1$s <=> CAST(:query AS %1$s)
                    LIMIT :rows
                )""".formatted(cast, space.id());
    }

    /**
     * {@code best} keeps each chunk's closest question (the lower number on a tie, as the more
     * likely question); the outer query orders by distance, which relaxed_order does not guarantee.
     */
    static final String CLOSEST_QUESTION = """
                , best AS (
                    SELECT DISTINCT ON (chunk_id) chunk_id, variant_no, distance
                    FROM hits
                    ORDER BY chunk_id, distance, variant_no
                )
                SELECT b.chunk_id, b.variant_no, b.distance, q.question
                FROM best b
                LEFT JOIN gata_chunk_questions q ON q.chunk_id = b.chunk_id AND q.question_no = b.variant_no
                ORDER BY b.distance, b.chunk_id
                LIMIT :chunks
                """;

    static String questionSql(EmbeddingSpace space) {
        return questionHits(space) + CLOSEST_QUESTION;
    }

    /**
     * As {@link #CLOSEST_QUESTION}, with each hit's question read before the reduction so a question
     * whose hash is {@code :exclude} cannot be a chunk's closest. {@code IS DISTINCT FROM} keeps a hit
     * whose question was deleted after the scan, as the search keeps it. The other questions of the
     * same chunk still count: a chunk found through a different question of its own is a fair hit.
     */
    static final String CLOSEST_QUESTION_HOLDOUT = """
                , best AS (
                    SELECT DISTINCT ON (h.chunk_id) h.chunk_id, h.variant_no, h.distance, q.question
                    FROM hits h
                    LEFT JOIN gata_chunk_questions q ON q.chunk_id = h.chunk_id AND q.question_no = h.variant_no
                    WHERE q.question_sha256 IS DISTINCT FROM CAST(:exclude AS char(64))
                    ORDER BY h.chunk_id, h.distance, h.variant_no
                )
                SELECT chunk_id, variant_no, distance, question
                FROM best
                ORDER BY distance, chunk_id
                LIMIT :chunks
                """;

    static String questionHoldoutSql(EmbeddingSpace space) {
        return questionHits(space) + CLOSEST_QUESTION_HOLDOUT;
    }

    /** Active chunks with words of the query or one of its codes, best first; see {@link KeywordSearch}. */
    public List<Ranked> keyword(String query, List<String> codes, Collection<UUID> projects, int limit) {
        return KeywordSearch.of(query).run(jdbc, KEYWORD_ROWS, Map.of("projects", ids(projects)), codes, limit);
    }

    /**
     * As {@link #keyword}, or as {@link #keywordWithin} when documents are given, with the abbreviations of the
     * query searched in both forms.
     *
     * @param terms the projects' glossary
     */
    public List<Ranked> keywordWithTerms(String query, List<String> codes, Collection<UUID> projects,
                                         @Nullable Collection<UUID> documents, int limit, List<Glossary.Term> terms) {
        return documents == null
                ? KeywordSearch.of(query).run(jdbc, KEYWORD_ROWS, Map.of("projects", ids(projects)), codes, limit, terms)
                : KeywordSearch.of(query).run(jdbc, KEYWORD_ROWS_WITHIN,
                Map.of("projects", ids(projects), "documents", ids(documents)), codes, limit, terms);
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

    /**
     * Images of the given chunks from gata_chunk_images, by chunk id: strongest link first, then in
     * document order. Chunks without images are absent.
     * <p>
     * The filter on chunk_id reaches inside the view (it is a DISTINCT ON key and every branch of
     * the union selects it), so this reads the chunks' own rows by primary key, not the whole view.
     */
    public Map<UUID, List<ChunkImage>> images(Collection<UUID> chunkIds) {
        if (chunkIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<ChunkImage>> images = new HashMap<>();
        jdbc.sql("""
                        SELECT chunk_id, image_id, via, element_index, page_idx, caption, title, kind, width, height
                        FROM gata_chunk_images
                        WHERE chunk_id = ANY (CAST(:ids AS uuid[]))
                        ORDER BY chunk_id, via_rank, element_index
                        """)
                .param("ids", ids(chunkIds))
                .query(rs -> {
                    UUID imageId = rs.getObject("image_id", UUID.class);
                    images.computeIfAbsent(rs.getObject("chunk_id", UUID.class), k -> new ArrayList<>())
                            .add(new ChunkImage(imageId, ChunkImage.Via.valueOf(rs.getString("via")),
                                    rs.getInt("element_index"), (Integer) rs.getObject("page_idx"),
                                    rs.getString("caption"), rs.getString("title"), rs.getString("kind"),
                                    (Integer) rs.getObject("width"), (Integer) rs.getObject("height"),
                                    ChunkImage.href(imageId)));
                });
        return images;
    }

    /** The object key and last update of an image row, if there is one. */
    public Optional<ImageFile> imageFile(UUID imageId) {
        return jdbc.sql("SELECT image_key, updated FROM gata_images WHERE id = :id")
                .param("id", imageId)
                .query((rs, n) -> new ImageFile(rs.getString("image_key"), rs.getTimestamp("updated").toInstant()))
                .optional();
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

    static String ids(Collection<UUID> ids) {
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

    /** {@code %code%} for ILIKE, with the pattern characters in the code escaped. */
    static String likePattern(String code) {
        return "%" + code.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private static List<String> strings(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
