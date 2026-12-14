package net.peaxy.gata.intake.questions.preview;

import net.peaxy.gata.intake.chunking.ChunkKind;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Reads the chunks a question preview is made for. Nothing here writes. */
@Repository
public class QuestionPreviewRepository {

    /**
     * A chunk with what decides its questions: its project's customer (which profiles it may use)
     * and the extraction profile version its run recorded (how many questions, which kinds).
     */
    public record ChunkRow(UUID chunkId, UUID documentId, String document, UUID projectId, UUID customerId,
                           ChunkKind kind, @Nullable String sectionPath, List<String> pageLabels, String header,
                           String text, boolean active, @Nullable UUID extractionProfileId) {
    }

    /** A chunk picked for review, without its text. */
    public record SampleRow(UUID chunkId, ChunkKind kind, String document, @Nullable String sectionPath,
                            List<String> pageLabels) {
    }

    private final JdbcClient jdbc;

    public QuestionPreviewRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The chunk, if its project and customer are not soft deleted. */
    public Optional<ChunkRow> chunk(UUID chunkId) {
        return jdbc.sql("""
                        SELECT c.id, c.document_id, d.original_filename, c.project_id, p.customer_id, c.kind,
                               c.section_path, c.page_labels, c.header, c.text, c.active, r.extraction_profile_id
                        FROM gata_chunks c
                        JOIN gata_documents d ON d.id = c.document_id
                        JOIN gata_projects p ON p.id = c.project_id
                        JOIN gata_customers cu ON cu.id = p.customer_id
                        JOIN gata_ingestion_runs r ON r.id = c.ingestion_run_id
                        WHERE c.id = :chunkId AND p.deleted_at IS NULL AND cu.deleted_at IS NULL
                        """)
                .param("chunkId", chunkId)
                .query((rs, n) -> new ChunkRow(rs.getObject("id", UUID.class), rs.getObject("document_id", UUID.class),
                        rs.getString("original_filename"), rs.getObject("project_id", UUID.class),
                        rs.getObject("customer_id", UUID.class), ChunkKind.valueOf(rs.getString("kind")),
                        rs.getString("section_path"), strings(rs.getArray("page_labels")), nonNull(rs, "header"),
                        nonNull(rs, "text"), rs.getBoolean("active"), rs.getObject("extraction_profile_id", UUID.class)))
                .optional();
    }

    /**
     * Up to {@code perKind} random active chunks of each kind in the project, ordered by kind. A
     * review needs every kind, and a plain random sample of a manual is mostly TEXT and TABLE_ROWS.
     */
    public List<SampleRow> sample(UUID projectId, int perKind) {
        return jdbc.sql("""
                        SELECT id, kind, original_filename, section_path, page_labels
                        FROM (
                            SELECT c.id, c.kind, d.original_filename, c.section_path, c.page_labels,
                                   row_number() OVER (PARTITION BY c.kind ORDER BY random()) AS rn
                            FROM gata_chunks c
                            JOIN gata_documents d ON d.id = c.document_id
                            WHERE c.active AND c.project_id = :projectId
                        ) picked
                        WHERE rn <= :perKind
                        ORDER BY kind, rn
                        """)
                .param("projectId", projectId)
                .param("perKind", perKind)
                .query((rs, n) -> new SampleRow(rs.getObject("id", UUID.class), ChunkKind.valueOf(rs.getString("kind")),
                        rs.getString("original_filename"), rs.getString("section_path"),
                        strings(rs.getArray("page_labels"))))
                .list();
    }

    public boolean projectActive(UUID projectId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM gata_projects p JOIN gata_customers c ON c.id = p.customer_id
                                       WHERE p.id = :id AND p.deleted_at IS NULL AND c.deleted_at IS NULL)
                        """)
                .param("id", projectId)
                .query(Boolean.class)
                .single();
    }

    private static String nonNull(ResultSet rs, String column) throws SQLException {
        String v = rs.getString(column);
        return v == null ? "" : v;
    }

    private static List<String> strings(@Nullable Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
