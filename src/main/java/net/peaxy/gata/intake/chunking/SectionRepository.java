package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.chunking.SectionRows.Row;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** gata_sections: a run's section tree. */
@Repository
public class SectionRepository {

    /** A chunk, the run it belongs to, and its section. */
    public record ChunkPlace(UUID runId, int ordinal, int sectionNo) {
    }

    private static final String COLUMNS = """
            section_no, parent_no, kind, number, title, heading, section_path, depth, synthetic, chunks,
            first_ordinal, last_ordinal, subtree_first_ordinal, subtree_last_ordinal, first_page_idx, last_page_idx""";

    private static final RowMapper<Row> ROW = (rs, n) -> new Row(rs.getInt("section_no"),
            (Integer) rs.getObject("parent_no"), rs.getString("kind"), rs.getString("number"), rs.getString("title"),
            rs.getString("heading"), rs.getString("section_path"), rs.getInt("depth"), rs.getBoolean("synthetic"),
            rs.getInt("chunks"), (Integer) rs.getObject("first_ordinal"), (Integer) rs.getObject("last_ordinal"),
            (Integer) rs.getObject("subtree_first_ordinal"), (Integer) rs.getObject("subtree_last_ordinal"),
            (Integer) rs.getObject("first_page_idx"), (Integer) rs.getObject("last_page_idx"));

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public SectionRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Replaces the run's sections in one transaction. The parent key is deferred, so the rows go in
     * as one statement in any order.
     */
    @Transactional
    public int replace(UUID runId, List<Row> rows) {
        jdbc.sql("DELETE FROM gata_sections WHERE ingestion_run_id = :runId").param("runId", runId).update();
        if (rows.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                        INSERT INTO gata_sections (ingestion_run_id, section_no, parent_no, kind, number, title, heading,
                            section_path, depth, synthetic, chunks, first_ordinal, last_ordinal, subtree_first_ordinal,
                            subtree_last_ordinal, first_page_idx, last_page_idx)
                        SELECT :runId, r.section_no, r.parent_no, r.kind, r.number, r.title, r.heading, r.section_path,
                               r.depth, r.synthetic, r.chunks, r.first_ordinal, r.last_ordinal, r.subtree_first_ordinal,
                               r.subtree_last_ordinal, r.first_page_idx, r.last_page_idx
                        FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS r(section_no integer, parent_no integer,
                            kind text, number text, title text, heading text, section_path text, depth integer,
                            synthetic boolean, chunks integer, first_ordinal integer, last_ordinal integer,
                            subtree_first_ordinal integer, subtree_last_ordinal integer, first_page_idx integer,
                            last_page_idx integer)
                        """)
                .param("runId", runId)
                .param("rows", json.writeValueAsString(rows.stream().map(SectionRepository::row).toList()))
                .update();
    }

    public List<Row> forRun(UUID runId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gata_sections WHERE ingestion_run_id = :runId ORDER BY section_no")
                .param("runId", runId)
                .query(ROW)
                .list();
    }

    public Optional<ChunkPlace> chunkPlace(UUID chunkId) {
        return jdbc.sql("SELECT ingestion_run_id, ordinal, section_no FROM gata_chunks WHERE id = :id")
                .param("id", chunkId)
                .query((rs, n) -> new ChunkPlace(rs.getObject("ingestion_run_id", UUID.class), rs.getInt("ordinal"),
                        rs.getInt("section_no")))
                .optional();
    }

    /** The section and every section above it, root first. */
    public List<Row> withAncestors(UUID runId, int sectionNo) {
        return jdbc.sql("""
                        WITH RECURSIVE up AS (
                            SELECT * FROM gata_sections WHERE ingestion_run_id = :runId AND section_no = :sectionNo
                            UNION ALL
                            SELECT s.* FROM gata_sections s
                            JOIN up ON s.ingestion_run_id = up.ingestion_run_id AND s.section_no = up.parent_no
                        )
                        SELECT %s FROM up ORDER BY section_no
                        """.formatted(COLUMNS))
                .param("runId", runId)
                .param("sectionNo", sectionNo)
                .query(ROW)
                .list();
    }

    private static Map<String, Object> row(Row r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("section_no", r.sectionNo());
        m.put("parent_no", r.parentNo());
        m.put("kind", r.kind());
        m.put("number", r.number());
        m.put("title", r.title());
        m.put("heading", r.heading());
        m.put("section_path", r.path());
        m.put("depth", r.depth());
        m.put("synthetic", r.synthetic());
        m.put("chunks", r.chunks());
        m.put("first_ordinal", r.firstOrdinal());
        m.put("last_ordinal", r.lastOrdinal());
        m.put("subtree_first_ordinal", r.subtreeFirst());
        m.put("subtree_last_ordinal", r.subtreeLast());
        m.put("first_page_idx", r.firstPageIdx());
        m.put("last_page_idx", r.lastPageIdx());
        return m;
    }
}
