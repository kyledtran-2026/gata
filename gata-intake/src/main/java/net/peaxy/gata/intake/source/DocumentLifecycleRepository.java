package net.peaxy.gata.intake.source;

import net.peaxy.gata.intake.ingestion.model.DocumentStatus;
import net.peaxy.gata.intake.ingestion.model.RetireReason;
import net.peaxy.gata.intake.objectstore.ObjectKeys;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** SQL for retiring, restoring and purging one document through the API. */
@Repository
public class DocumentLifecycleRepository {

    public record DocumentRef(UUID id, UUID projectId, UUID sourceId, String customerObjectName,
                              String projectObjectName, DocumentStatus status, @Nullable RetireReason retiredReason,
                              @Nullable Instant retiredAt) {
    }

    /** The document and its descendants (attachments, at any depth). */
    private static final String TREE = """
            WITH RECURSIVE tree AS (
                SELECT id FROM gata_documents WHERE id = :id
                UNION
                SELECT d.id FROM gata_documents d JOIN tree t ON d.parent_document_id = t.id
            )
            """;

    private final JdbcClient jdbc;

    public DocumentLifecycleRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The document, if it and its project and customer are not soft deleted. */
    public Optional<DocumentRef> find(UUID documentId, boolean lock) {
        return jdbc.sql("""
                        SELECT d.id, d.project_id, d.source_id, c.object_name AS customer_object_name,
                               p.object_name AS project_object_name, d.status, d.retired_reason, d.retired_at
                        FROM gata_documents d
                        JOIN gata_projects p ON p.id = d.project_id
                        JOIN gata_customers c ON c.id = p.customer_id
                        WHERE d.id = :id AND p.deleted_at IS NULL AND c.deleted_at IS NULL
                        """ + (lock ? "FOR UPDATE OF d" : ""))
                .param("id", documentId)
                .query((rs, n) -> {
                    Timestamp retiredAt = rs.getTimestamp("retired_at");
                    String reason = rs.getString("retired_reason");
                    return new DocumentRef(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                            rs.getObject("source_id", UUID.class), rs.getString("customer_object_name"),
                            rs.getString("project_object_name"), DocumentStatus.valueOf(rs.getString("status")),
                            reason == null ? null : RetireReason.valueOf(reason),
                            retiredAt == null ? null : retiredAt.toInstant());
                })
                .optional();
    }

    /**
     * Retires the document as MANUAL. A document already retired for another reason becomes MANUAL
     * too, so a later sync leaves it alone; its retirement time is kept.
     */
    public void retireManual(UUID documentId) {
        jdbc.sql("""
                        UPDATE gata_documents
                        SET status = 'RETIRED', retired_at = coalesce(retired_at, now()), retired_reason = 'MANUAL'
                        WHERE id = :id
                        """)
                .param("id", documentId)
                .update();
    }

    public boolean restore(UUID documentId) {
        return jdbc.sql("""
                        UPDATE gata_documents
                        SET status = 'ACTIVE', retired_at = NULL, retired_reason = NULL
                        WHERE id = :id AND status = 'RETIRED'
                        """)
                .param("id", documentId)
                .update() == 1;
    }

    /**
     * Locks the runs of the document and its descendants and returns how many there are; the
     * worker claims runs with SKIP LOCKED, so it cannot claim one while the purge decides.
     *
     * @return {total runs, runs a worker holds with a live lease}
     */
    public int[] lockRuns(UUID documentId) {
        List<Boolean> live = jdbc.sql(TREE + """
                        SELECT (r.step_status = 'RUNNING' AND r.lease_expires_at > now()) AS live
                        FROM gata_ingestion_runs r
                        JOIN gata_document_versions v ON v.id = r.version_id
                        WHERE v.document_id IN (SELECT id FROM tree)
                        FOR UPDATE OF r
                        """)
                .param("id", documentId)
                .query(Boolean.class)
                .list();
        return new int[]{live.size(), (int) live.stream().filter(Boolean.TRUE::equals).count()};
    }

    /** Object store folders of the document and its descendants. */
    public List<String> objectPrefixes(DocumentRef document) {
        return jdbc.sql(TREE + "SELECT d.object_name FROM gata_documents d WHERE d.id IN (SELECT id FROM tree)")
                .param("id", document.id())
                .query(String.class)
                .list()
                .stream()
                .map(name -> ObjectKeys.documentPrefix(document.customerObjectName(), document.projectObjectName(), name))
                .toList();
    }

    /** Deletes the document; versions, runs, chunks and descendants go by cascade. Returns the documents deleted. */
    public int delete(UUID documentId) {
        int documents = jdbc.sql(TREE + "SELECT count(*) FROM tree")
                .param("id", documentId)
                .query(Integer.class)
                .single();
        jdbc.sql("DELETE FROM gata_documents WHERE id = :id")
                .param("id", documentId)
                .update();
        return documents;
    }
}
