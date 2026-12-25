package net.peaxy.gata.intake.ingestion.settings;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.UUID;

/** gata_documents.subject: what a document covers, as a person named it. */
@Repository
public class DocumentSubjectRepository {

    private final JdbcClient jdbc;

    public DocumentSubjectRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Null for a document without a subject, or not found. */
    public @Nullable String find(UUID documentId) {
        // Filtered on NOT NULL, because a single-column query cannot return a null value.
        return jdbc.sql("SELECT subject FROM gata_documents WHERE id = :documentId AND subject IS NOT NULL")
                .param("documentId", documentId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    /** Sets the subject; null removes it. */
    public void save(UUID documentId, @Nullable String subject) {
        jdbc.sql("UPDATE gata_documents SET subject = :subject WHERE id = :documentId")
                .param("documentId", documentId)
                .param("subject", subject)
                .update();
    }
}
