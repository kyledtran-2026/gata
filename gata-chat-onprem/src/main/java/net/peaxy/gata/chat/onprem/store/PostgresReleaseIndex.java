package net.peaxy.gata.chat.onprem.store;

import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.chat.core.store.LinkedImage;
import net.peaxy.gata.chat.core.store.LoadedRelease;
import net.peaxy.gata.chat.core.store.QuestionHit;
import net.peaxy.gata.chat.core.store.ReleaseIndex;
import net.peaxy.gata.chat.core.store.SectionKey;
import net.peaxy.gata.core.embedding.Vectors;
import net.peaxy.gata.core.release.ChunkKind;
import net.peaxy.gata.core.release.ChunkRecord;
import net.peaxy.gata.core.release.DocumentRecord;
import net.peaxy.gata.core.release.ImageRecord;
import net.peaxy.gata.core.release.ImageVia;
import net.peaxy.gata.core.release.SectionRecord;
import net.peaxy.gata.core.search.Ranked;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.support.AbstractSqlTypeValue;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Searches one release schema. The candidate queries are those of GATA-Intake's search without its
 * project, space and active-run filters, so a release ranks here as it did in Intake's evaluation.
 */
final class PostgresReleaseIndex implements ReleaseIndex {

    /** pgvector's upper bound for hnsw.ef_search. */
    static final int MAX_EF_SEARCH = 1000;

    /** Added per code found. A word score is below 1, so a chunk with the part number ranks above prose. */
    private static final double CODE_WEIGHT = 1.0;

    /** undefined_table: a release's tables only disappear with their schema. */
    private static final String UNDEFINED_TABLE = "42P01";

    private static final RowMapper<ChunkRecord> CHUNK = (rs, n) -> new ChunkRecord(rs.getObject("id", UUID.class),
            rs.getObject("document_id", UUID.class), rs.getInt("document_version"), rs.getInt("ordinal"),
            ChunkKind.valueOf(rs.getString("kind")), rs.getInt("section_no"), rs.getString("section_path"),
            rs.getString("header"), rs.getString("text"), rs.getInt("token_count"), rs.getInt("first_page_idx"),
            rs.getInt("last_page_idx"), List.of((String[]) rs.getArray("page_labels").getArray()),
            rs.getString("embed_sha256"));

    private static final RowMapper<SectionRecord> SECTION = (rs, n) -> new SectionRecord(
            rs.getObject("document_id", UUID.class), rs.getInt("section_no"), rs.getObject("parent_no", Integer.class),
            rs.getString("kind"), rs.getString("number"), rs.getString("title"), rs.getString("heading"),
            rs.getString("section_path"), rs.getInt("depth"), rs.getObject("first_ordinal", Integer.class),
            rs.getObject("last_ordinal", Integer.class), rs.getObject("subtree_first_ordinal", Integer.class),
            rs.getObject("subtree_last_ordinal", Integer.class), rs.getObject("first_page_idx", Integer.class),
            rs.getObject("last_page_idx", Integer.class));

    private static final RowMapper<DocumentRecord> DOCUMENT = (rs, n) -> {
        OffsetDateTime modified = rs.getObject("source_modified_at", OffsetDateTime.class);
        return new DocumentRecord(rs.getObject("id", UUID.class), rs.getInt("version"),
                rs.getObject("version_id", UUID.class), rs.getObject("run_id", UUID.class), rs.getString("title"),
                rs.getString("source_url"), rs.getString("source_path"), rs.getObject("parent_document_id", UUID.class),
                rs.getString("version_token"), modified == null ? null : modified.toInstant(),
                rs.getString("content_type"), rs.getString("original_filename"),
                rs.getObject("page_count", Integer.class), rs.getBoolean("required"), rs.getString("source_file"),
                rs.getString("page_file"));
    };

    private static final RowMapper<ImageRecord> IMAGE = (rs, n) -> new ImageRecord(rs.getObject("id", UUID.class),
            rs.getObject("document_id", UUID.class), rs.getInt("page_idx"), rs.getString("file"),
            rs.getString("sha256"), rs.getString("caption"), rs.getString("title"), rs.getString("kind"),
            rs.getString("description"), rs.getInt("width"), rs.getInt("height"));

    private final LoadedRelease release;
    private final JdbcClient jdbc;
    private final TransactionTemplate readOnly;
    private final StoreProperties props;
    private final int dimension;

    // Built once per release: the schema is the only part that differs between releases.
    // The vector queries are visible to the test that checks their plans.
    final String contentSql;
    final String questionSql;
    private final String keywordSql;
    private final String chunksSql;
    private final String passageSql;
    private final String sectionsSql;
    private final String documentsSql;
    private final String imagesSql;
    private final String imageSql;

    PostgresReleaseIndex(LoadedRelease release, SchemaName schema, JdbcClient jdbc,
                         PlatformTransactionManager transactions, StoreProperties props) {
        this.release = release;
        this.jdbc = jdbc;
        this.props = props;
        this.dimension = release.manifest().embeddingSpace().dimension();
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setReadOnly(true);
        this.readOnly.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        // Both vector queries sort again outside hits: a relaxed-order index scan can return neighbors
        // slightly out of order.
        this.contentSql = """
                WITH hits AS MATERIALIZED (
                    SELECT chunk_id, embedding <=> CAST(:query AS halfvec) AS distance
                    FROM %s.chunk_vectors
                    ORDER BY embedding <=> CAST(:query AS halfvec)
                    LIMIT :limit
                )
                SELECT chunk_id, distance FROM hits ORDER BY distance, chunk_id
                """.formatted(schema);
        // hits is the index scan, best keeps each chunk's closest question, and only the rows returned
        // read their question's text.
        this.questionSql = """
                WITH hits AS MATERIALIZED (
                    SELECT chunk_id, question_no, embedding <=> CAST(:query AS halfvec) AS distance
                    FROM %1$s.question_vectors
                    WHERE question_no <= :maxQuestions
                    ORDER BY embedding <=> CAST(:query AS halfvec)
                    LIMIT :rows
                ), best AS (
                    SELECT DISTINCT ON (chunk_id) chunk_id, question_no, distance
                    FROM hits
                    ORDER BY chunk_id, distance, question_no
                ), nearest AS (
                    SELECT * FROM best ORDER BY distance, chunk_id LIMIT :limit
                )
                SELECT n.chunk_id, n.distance, n.question_no, q.text
                FROM nearest n
                JOIN %1$s.questions q USING (chunk_id, question_no)
                ORDER BY n.distance, n.chunk_id
                """.formatted(schema);
        // websearch_to_tsquery accepts whatever people type. Rank normalization 32 keeps the word score
        // below 1, so long chunks do not win by length and a code always outweighs words.
        this.keywordSql = """
                WITH q AS (SELECT websearch_to_tsquery('english', :query) AS tsq)
                SELECT c.id,
                       ts_rank_cd(c.tsv, q.tsq, 32)
                         + :codeWeight * (SELECT count(*) FROM unnest(:patterns) p WHERE c.text ILIKE p) AS score
                FROM %s.chunks c, q
                WHERE c.tsv @@ q.tsq OR c.text ILIKE ANY (:patterns)
                ORDER BY score DESC, c.id
                LIMIT :limit
                """.formatted(schema);
        String chunkColumns = "SELECT id, document_id, document_version, ordinal, kind, section_no, section_path, header, "
                + "text, token_count, first_page_idx, last_page_idx, page_labels, embed_sha256 FROM " + schema + ".chunks ";
        this.chunksSql = chunkColumns + "WHERE id = ANY (:ids)";
        this.passageSql = chunkColumns + "WHERE document_id = :document AND ordinal BETWEEN :first AND :last ORDER BY ordinal";
        this.sectionsSql = """
                SELECT s.* FROM unnest(:documents, :numbers) AS k (document_id, section_no)
                JOIN %s.sections s USING (document_id, section_no)
                """.formatted(schema);
        this.documentsSql = "SELECT * FROM " + schema + ".documents WHERE id = ANY (:ids)";
        this.imagesSql = """
                SELECT l.chunk_id, l.via, l.position, i.*
                FROM %1$s.chunk_images l JOIN %1$s.images i ON i.id = l.image_id
                WHERE l.chunk_id = ANY (:ids)
                ORDER BY l.chunk_id, l.position
                """.formatted(schema);
        this.imageSql = "SELECT * FROM " + schema + ".images WHERE id = :id";
    }

    @Override
    public LoadedRelease release() {
        return release;
    }

    // ---------------------------------------------------------------- candidates

    @Override
    public List<Ranked> content(float[] query, int limit) {
        String vector = vector(query);
        return read(() -> readOnly.execute(status -> {
            tune(limit);
            return jdbc.sql(contentSql).param("query", vector).param("limit", limit)
                    .query((rs, n) -> new Ranked(rs.getObject("chunk_id", UUID.class), rs.getDouble("distance")))
                    .list();
        }));
    }

    @Override
    public List<QuestionHit> questions(float[] query, int maxQuestions, int limit) {
        String vector = vector(query);
        int rows = Math.multiplyExact(limit, props.questionOverfetch());
        return read(() -> readOnly.execute(status -> {
            tune(rows);
            return jdbc.sql(questionSql).param("query", vector).param("maxQuestions", maxQuestions)
                    .param("rows", rows).param("limit", limit)
                    .query((rs, n) -> new QuestionHit(rs.getObject("chunk_id", UUID.class), rs.getDouble("distance"),
                            rs.getInt("question_no"), rs.getString("text")))
                    .list();
        }));
    }

    @Override
    public List<Ranked> keywords(String query, List<String> codes, int limit) {
        var patterns = array("text", codes.stream().map(PostgresReleaseIndex::containing).toArray());
        return read(() -> jdbc.sql(keywordSql)
                .param("query", query).param("codeWeight", CODE_WEIGHT).param("patterns", patterns).param("limit", limit)
                .query((rs, n) -> new Ranked(rs.getObject("id", UUID.class), rs.getDouble("score")))
                .list());
    }

    /**
     * Settings of this transaction only. ef_search covers at least the rows asked for; the iterative
     * scan goes on past it when the question filter or a large limit needs more.
     */
    private void tune(int rows) {
        jdbc.sql("SELECT set_config('hnsw.ef_search', :ef, true), set_config('hnsw.iterative_scan', 'relaxed_order', true)")
                .param("ef", Integer.toString(Math.min(MAX_EF_SEARCH, Math.max(props.efSearch(), rows))))
                .query((rs, n) -> rs.getString(1)).single();
    }

    private String vector(float[] query) {
        if (query.length != dimension) {
            throw new IllegalArgumentException("A query vector of " + query.length + " values; release "
                    + release.manifest().name() + " has " + dimension);
        }
        return Vectors.literal(query);
    }

    /** {@code %code%}, with the characters ILIKE treats as patterns escaped. */
    private static String containing(String code) {
        return "%" + code.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    // ---------------------------------------------------------------- records

    @Override
    public Map<UUID, ChunkRecord> chunks(Collection<UUID> chunkIds) {
        return byId(chunkIds, chunksSql, CHUNK, ChunkRecord::id);
    }

    @Override
    public List<ChunkRecord> passage(UUID documentId, int firstOrdinal, int lastOrdinal) {
        return read(() -> jdbc.sql(passageSql)
                .param("document", documentId).param("first", firstOrdinal).param("last", lastOrdinal)
                .query(CHUNK).list());
    }

    @Override
    public Map<SectionKey, SectionRecord> sections(Collection<SectionKey> keys) {
        if (keys.isEmpty()) {
            return Map.of();
        }
        List<SectionKey> distinct = keys.stream().distinct().toList();
        return read(() -> jdbc.sql(sectionsSql)
                .param("documents", array("uuid", distinct.stream().map(SectionKey::documentId).toArray()))
                .param("numbers", array("int4", distinct.stream().map(SectionKey::sectionNo).toArray()))
                .query(SECTION).list()).stream()
                .collect(Collectors.toMap(s -> new SectionKey(s.documentId(), s.sectionNo()), Function.identity()));
    }

    @Override
    public Map<UUID, DocumentRecord> documents(Collection<UUID> documentIds) {
        return byId(documentIds, documentsSql, DOCUMENT, DocumentRecord::id);
    }

    @Override
    public Map<UUID, List<LinkedImage>> images(Collection<UUID> chunkIds) {
        record Link(UUID chunkId, LinkedImage image) {
        }
        Map<UUID, List<LinkedImage>> images = new HashMap<>();
        if (!chunkIds.isEmpty()) {
            read(() -> jdbc.sql(imagesSql).param("ids", array("uuid", chunkIds.toArray()))
                    .query((rs, n) -> new Link(rs.getObject("chunk_id", UUID.class), new LinkedImage(IMAGE.mapRow(rs, n),
                            ImageVia.valueOf(rs.getString("via")), rs.getInt("position"))))
                    .list())
                    .forEach(l -> images.computeIfAbsent(l.chunkId(), id -> new ArrayList<>()).add(l.image()));
        }
        return images;
    }

    @Override
    public Optional<ImageRecord> image(UUID imageId) {
        return read(() -> jdbc.sql(imageSql).param("id", imageId).query(IMAGE).optional());
    }

    private <T> Map<UUID, T> byId(Collection<UUID> ids, String sql, RowMapper<T> mapper, Function<T, UUID> id) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return read(() -> jdbc.sql(sql).param("ids", array("uuid", ids.toArray())).query(mapper).list()).stream()
                .collect(Collectors.toMap(id, Function.identity()));
    }

    /** One array parameter: a list would become a placeholder per value, and a new statement for every count. */
    private static AbstractSqlTypeValue array(String type, Object[] values) {
        return new AbstractSqlTypeValue() {
            @Override
            protected Object createTypeValue(Connection connection, int sqlType, @Nullable String typeName)
                    throws SQLException {
                return connection.createArrayOf(type, values);
            }
        };
    }

    private <T> T read(Supplier<T> query) {
        try {
            return query.get();
        } catch (BadSqlGrammarException e) {
            if (UNDEFINED_TABLE.equals(e.getSQLException().getSQLState())) {
                throw new ChatException.NotFound("Release " + release.manifest().name() + " is no longer loaded");
            }
            throw e;
        }
    }
}
