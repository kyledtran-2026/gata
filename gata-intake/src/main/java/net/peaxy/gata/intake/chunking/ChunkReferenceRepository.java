package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.chunking.ReferenceFinder.Reference;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** gata_chunk_references and the run's printed document id. */
@Repository
public class ChunkReferenceRepository {

    /** A reference with its target as of now (gata_chunk_reference_targets). */
    public record TargetRow(String kind, String label, @Nullable UUID targetDocumentId, @Nullable Integer targetSectionNo,
                            @Nullable Integer targetElementIndex) {
    }

    /** References of one kind in a run: how many, how many resolve, and the labels most often unresolved. */
    public record KindSummary(String kind, long references, long resolved, List<String> topUnresolved) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ChunkReferenceRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Stores the references of the run's chunks, by chunk ordinal. Called after the chunks were
     * replaced, which deleted the old references with them; the chunk ids come from the run and
     * ordinal, in one statement.
     */
    public int insert(UUID runId, Map<Integer, List<Reference>> byOrdinal) {
        List<Map<String, Object>> rows = new ArrayList<>();
        byOrdinal.forEach((ordinal, refs) -> refs.forEach(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ordinal", ordinal);
            m.put("kind", r.kind().code());
            m.put("label", r.label());
            m.put("target_section_no", r.targetSectionNo());
            m.put("target_element_index", r.targetElementIndex());
            rows.add(m);
        }));
        if (rows.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                        INSERT INTO gata_chunk_references (chunk_id, kind, label, target_section_no, target_element_index)
                        SELECT c.id, r.kind, r.label, r.target_section_no, r.target_element_index
                        FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS r(ordinal integer, kind text, label text,
                            target_section_no integer, target_element_index integer)
                        JOIN gata_chunks c ON c.ingestion_run_id = :runId AND c.ordinal = r.ordinal
                        ON CONFLICT DO NOTHING
                        """)
                .param("runId", runId)
                .param("rows", json.writeValueAsString(rows))
                .update();
    }

    public void setPrintedDocumentId(UUID runId, @Nullable String printedDocumentId) {
        jdbc.sql("UPDATE gata_ingestion_runs SET printed_document_id = :id WHERE id = :runId")
                .param("runId", runId)
                .param("id", printedDocumentId == null || printedDocumentId.isBlank() ? null : printedDocumentId.strip())
                .update();
    }

    public boolean chunkExists(UUID chunkId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM gata_chunks WHERE id = :id)")
                .param("id", chunkId).query(Boolean.class).single();
    }

    public List<TargetRow> forChunk(UUID chunkId) {
        return jdbc.sql("""
                        SELECT kind, label, target_document_id, target_section_no, target_element_index
                        FROM gata_chunk_reference_targets
                        WHERE chunk_id = :chunkId
                        ORDER BY kind, label
                        """)
                .param("chunkId", chunkId)
                .query((rs, n) -> new TargetRow(rs.getString("kind"), rs.getString("label"),
                        rs.getObject("target_document_id", UUID.class), (Integer) rs.getObject("target_section_no"),
                        (Integer) rs.getObject("target_element_index")))
                .list();
    }

    /** Per kind, with the {@code top} unresolved labels by the chunks naming them. */
    public List<KindSummary> summary(UUID runId, int top) {
        Map<String, long[]> counts = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT kind, count(*) AS refs, count(target_document_id) AS resolved
                        FROM gata_chunk_reference_targets
                        WHERE ingestion_run_id = :runId
                        GROUP BY kind
                        ORDER BY kind
                        """)
                .param("runId", runId)
                .query((rs, n) -> Map.entry(rs.getString("kind"), new long[]{rs.getLong("refs"), rs.getLong("resolved")}))
                .list()
                .forEach(e -> counts.put(e.getKey(), e.getValue()));
        List<KindSummary> out = new ArrayList<>();
        counts.forEach((kind, c) -> out.add(new KindSummary(kind, c[0], c[1], jdbc.sql("""
                        SELECT label
                        FROM gata_chunk_reference_targets
                        WHERE ingestion_run_id = :runId AND kind = :kind AND target_document_id IS NULL
                        GROUP BY label
                        ORDER BY count(*) DESC, label
                        LIMIT :top
                        """)
                .param("runId", runId)
                .param("kind", kind)
                .param("top", top)
                .query(String.class)
                .list())));
        return out;
    }
}
