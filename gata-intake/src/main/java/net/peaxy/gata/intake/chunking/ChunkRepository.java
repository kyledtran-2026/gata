package net.peaxy.gata.intake.chunking;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Writes a run's chunks to gata_chunks.
 *
 * <p>Every attempt of step 400 replaces all of the run's chunks in one transaction: a reader sees the
 * old set or the new one, never half. The rows go in as one JSON parameter, one statement for the
 * whole run. Project, document, and active are set by the table's trigger from the run, and the
 * embed hash is checked by a constraint against the database's own form of the embedded text.
 *
 * <p>Replacing the chunks deletes their vectors (ON DELETE CASCADE). Step 700 then embeds the new
 * chunks, reusing vectors of earlier runs of the document wherever the embedded text is unchanged.
 */
@Repository
public class ChunkRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ChunkRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional
    public int replace(UUID runId, List<ChunkDraft> chunks, String tokenizerSha256, String chunkerVersion) {
        jdbc.sql("DELETE FROM gata_chunks WHERE ingestion_run_id = :runId").param("runId", runId).update();
        if (chunks.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                        INSERT INTO gata_chunks (ingestion_run_id, ordinal, kind, section_no, section_path, header, text,
                            token_count, tokenizer_sha256, first_page_idx, last_page_idx, page_labels, element_indexes,
                            table_id, embed_sha256, chunker_version)
                        SELECT :runId, r.ordinal, r.kind, r.section_no, r.section_path, r.header, r.text, r.token_count,
                               :tokenizerSha256, r.first_page_idx, r.last_page_idx,
                               ARRAY(SELECT e FROM jsonb_array_elements_text(r.page_labels) WITH ORDINALITY AS a(e, n)
                                     ORDER BY n),
                               ARRAY(SELECT e::integer FROM jsonb_array_elements_text(r.element_indexes)
                                     WITH ORDINALITY AS a(e, n) ORDER BY n),
                               r.table_id, r.embed_sha256, :chunkerVersion
                        FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS r(ordinal integer, kind text, section_no integer,
                            section_path text, header text, text text, token_count integer, first_page_idx integer,
                            last_page_idx integer, page_labels jsonb, element_indexes jsonb, table_id uuid,
                            embed_sha256 text)
                        """)
                .param("runId", runId)
                .param("tokenizerSha256", tokenizerSha256)
                .param("chunkerVersion", chunkerVersion)
                .param("rows", json.writeValueAsString(chunks.stream().map(ChunkRepository::row).toList()))
                .update();
    }

    private static Map<String, Object> row(ChunkDraft c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ordinal", c.ordinal());
        m.put("kind", c.kind().name());
        m.put("section_no", c.sectionNo());
        m.put("section_path", c.sectionPath());
        m.put("header", c.header());
        m.put("text", c.text());
        m.put("token_count", c.tokenCount());
        m.put("first_page_idx", c.firstPageIdx());
        m.put("last_page_idx", c.lastPageIdx());
        m.put("page_labels", c.pageLabels());
        m.put("element_indexes", c.elementIndexes());
        m.put("table_id", c.tableId());
        m.put("embed_sha256", c.embedSha256());
        return m;
    }
}
