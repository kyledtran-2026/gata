package net.peaxy.gata.intake.search;

import net.peaxy.gata.core.embedding.Vectors;
import net.peaxy.gata.core.search.Ranked;
import net.peaxy.gata.intake.baseline.BaselineLevel;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import net.peaxy.gata.intake.search.ChunkSearchRepository.ChunkDetail;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The retrievals of {@link ChunkSearchRepository} over one level of the baseline tables: content
 * vectors and keywords. Baselines have no questions and no images.
 *
 * <p>The scoring is the live index's, so a difference between two results comes from what is indexed:
 * the same distance on the same type, and the same text rank and weight per code. Only the vector scan
 * differs: it is exact, because these tables have no vector index.
 *
 * <p>Rows of the active runs of ACTIVE documents only, joined through gata_documents: the live
 * index's {@code active} column says the same.
 */
@Repository
public class BaselineSearchRepository {

    /** gata_chunks.kind of running text, the only kind a baseline has. */
    static final String KIND = "TEXT";

    private final JdbcClient jdbc;

    public BaselineSearchRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The nearest vectors of the level in the space, in the given projects, closest first. */
    public List<Ranked> content(EmbeddingSpace space, float[] query, Collection<UUID> projects, BaselineLevel level,
                                int limit) {
        return jdbc.sql(contentSql(space))
                .param("query", Vectors.literal(query))
                .param("projects", ids(projects))
                .param("level", level.code())
                .param("spaceId", space.id())
                .param("limit", limit)
                .query((rs, n) -> new Ranked(rs.getObject("id", UUID.class), rs.getDouble("distance")))
                .list();
    }

    /** The cast is the live search's, from the space row, so both compare vectors at the same precision. */
    static String contentSql(EmbeddingSpace space) {
        return """
                SELECT c.id, e.embedding::%1$s <=> CAST(:query AS %1$s) AS distance
                FROM gata_documents d
                JOIN gata_baseline_chunks c ON c.ingestion_run_id = d.active_run_id AND c.level = :level
                JOIN gata_baseline_embeddings e ON e.chunk_id = c.id AND e.space_id = :spaceId
                WHERE d.status = 'ACTIVE' AND d.project_id = ANY (CAST(:projects AS uuid[]))
                ORDER BY distance, c.id
                LIMIT :limit
                """.formatted(space.searchCast());
    }

    /** Chunks of the level matching the query's words or containing one of its codes, best first. */
    public List<Ranked> keyword(String query, List<String> codes, Collection<UUID> projects, BaselineLevel level,
                                int limit) {
        return jdbc.sql("""
                        WITH q AS (SELECT websearch_to_tsquery('english', :query) AS tsq)
                        SELECT c.id,
                               ts_rank_cd(c.tsv, q.tsq, 32)
                                 + :codeWeight * (SELECT count(*) FROM unnest(CAST(:patterns AS text[])) p
                                                  WHERE c.text ILIKE p) AS score
                        FROM gata_baseline_chunks c
                        JOIN gata_documents d ON d.active_run_id = c.ingestion_run_id AND d.status = 'ACTIVE'
                        CROSS JOIN q
                        WHERE c.level = :level
                          AND c.project_id = ANY (CAST(:projects AS uuid[]))
                          AND (c.tsv @@ q.tsq OR c.text ILIKE ANY (CAST(:patterns AS text[])))
                        ORDER BY score DESC, c.id
                        LIMIT :limit
                        """)
                .param("query", query)
                .param("codeWeight", ChunkSearchRepository.CODE_WEIGHT)
                .param("patterns", ChunkSearchRepository.arrayLiteral(
                        codes.stream().map(ChunkSearchRepository::likePattern).toList()))
                .param("projects", ids(projects))
                .param("level", level.code())
                .param("limit", limit)
                .query((rs, n) -> new Ranked(rs.getObject("id", UUID.class), rs.getDouble("score")))
                .list();
    }

    /** Details of the given baseline chunks, by id; ids no longer present are absent. */
    public Map<UUID, ChunkDetail> details(Collection<UUID> chunkIds) {
        if (chunkIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, ChunkDetail> details = new HashMap<>();
        jdbc.sql("""
                        SELECT c.id, c.document_id, d.original_filename, c.project_id, c.ordinal, c.section_path,
                               c.page_labels, c.header, c.text
                        FROM gata_baseline_chunks c
                        JOIN gata_documents d ON d.id = c.document_id
                        WHERE c.id = ANY (CAST(:ids AS uuid[]))
                        """)
                .param("ids", ids(chunkIds))
                .query((rs, n) -> new ChunkDetail(rs.getObject("id", UUID.class), rs.getObject("document_id", UUID.class),
                        rs.getString("original_filename"), rs.getObject("project_id", UUID.class), rs.getInt("ordinal"),
                        KIND, rs.getString("section_path"), strings(rs.getArray("page_labels")),
                        rs.getString("header"), rs.getString("text")))
                .list()
                .forEach(d -> details.put(d.chunkId(), d));
        return details;
    }

    private static String ids(Collection<UUID> ids) {
        return ChunkSearchRepository.arrayLiteral(ids.stream().map(UUID::toString).toList());
    }

    private static List<String> strings(@Nullable Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
