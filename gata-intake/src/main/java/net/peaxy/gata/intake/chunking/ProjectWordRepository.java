package net.peaxy.gata.intake.chunking;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** gata_project_words: the words a project adds to the spelling dictionary. */
@Repository
public class ProjectWordRepository {

    public record WordRow(String word, @Nullable String note, Instant created, Instant updated) {
    }

    private final JdbcClient jdbc;

    public ProjectWordRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<WordRow> forProject(UUID projectId) {
        return jdbc.sql("""
                        SELECT word, note, created, updated
                        FROM gata_project_words
                        WHERE project_id = :projectId
                        ORDER BY word
                        """)
                .param("projectId", projectId)
                .query((rs, n) -> new WordRow(rs.getString("word"), rs.getString("note"),
                        rs.getObject("created", OffsetDateTime.class).toInstant(),
                        rs.getObject("updated", OffsetDateTime.class).toInstant()))
                .list();
    }

    /** The words step 400 adds to a document's word test: its project's, in lower case. */
    public Set<String> forDocument(UUID documentId) {
        return Set.copyOf(jdbc.sql("""
                        SELECT w.word
                        FROM gata_project_words w
                        JOIN gata_documents d ON d.project_id = w.project_id
                        WHERE d.id = :documentId
                        """)
                .param("documentId", documentId)
                .query(String.class)
                .list());
    }

    /** Adds the word, or replaces its note when the project has it already. */
    public WordRow upsert(UUID projectId, String word, @Nullable String note) {
        return jdbc.sql("""
                        INSERT INTO gata_project_words (project_id, word, note)
                        VALUES (:projectId, :word, :note)
                        ON CONFLICT (project_id, word) DO UPDATE
                            SET note = EXCLUDED.note, updated = now()
                        RETURNING word, note, created, updated
                        """)
                .param("projectId", projectId)
                .param("word", word)
                .param("note", note)
                .query((rs, n) -> new WordRow(rs.getString("word"), rs.getString("note"),
                        rs.getObject("created", OffsetDateTime.class).toInstant(),
                        rs.getObject("updated", OffsetDateTime.class).toInstant()))
                .single();
    }

    public boolean delete(UUID projectId, String word) {
        return jdbc.sql("DELETE FROM gata_project_words WHERE project_id = :projectId AND word = :word")
                .param("projectId", projectId)
                .param("word", word)
                .update() == 1;
    }

    /** Whether the project and its customer are not soft deleted. */
    public boolean projectActive(UUID projectId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM gata_projects p JOIN gata_customers c ON c.id = p.customer_id
                                       WHERE p.id = :id AND p.deleted_at IS NULL AND c.deleted_at IS NULL)
                        """)
                .param("id", projectId)
                .query(Boolean.class)
                .single();
    }
}
