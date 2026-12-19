package net.peaxy.gata.intake.extraction.profile;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.peaxy.gata.intake.ingestion.step.Step;

/**
 * SQL for gata_extraction_profiles and the profile lookups of runs, documents and projects. JdbcClient, like
 * the other ingestion tables, because versions are numbered in SQL under an advisory lock.
 *
 * <p>{@code customerId} null means the built-in scope. It is passed with {@code CAST(... AS uuid)}
 * so Postgres knows the parameter's type when the value is null.
 */
@Repository
public class ExtractionProfileRepository {

    /** A stored profile version, without its parsed rules. */
    public record ProfileRow(UUID id, @Nullable UUID customerId, String name, int version, String description,
                             String source, String sha256, boolean builtin, Instant created) {
    }

    /** A document with MinerU output, for recommendations and previews. */
    public record ParsedDocument(UUID documentId, String filename, UUID runId, String runPrefix) {
    }

    /**
     * What decides a document's profile: the document's own choice, else its project's candidates,
     * else every profile visible to the customer.
     */
    public record DocumentProfileContext(UUID documentId, @Nullable UUID documentProfileId, UUID projectId,
                                         UUID customerId) {
    }

    /** A run's recorded profile, which wins over its document's context so a repeated step keeps its rules. */
    public record RunProfileContext(@Nullable UUID runProfileId, DocumentProfileContext document) {
    }

    private static final String COLUMNS = "id, customer_id, name, version, description, source, sha256, builtin, created";

    private final JdbcClient jdbc;

    public ExtractionProfileRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<ProfileRow> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gata_extraction_profiles WHERE id = :id")
                .param("id", id)
                .query(ROW)
                .optional();
    }

    public Optional<ProfileRow> latest(@Nullable UUID customerId, String name) {
        return jdbc.sql("""
                        SELECT %s
                        FROM gata_extraction_profiles
                        WHERE customer_id IS NOT DISTINCT FROM CAST(:customerId AS uuid) AND name = :name
                        ORDER BY version DESC
                        LIMIT 1
                        """.formatted(COLUMNS))
                .param("customerId", customerId)
                .param("name", name)
                .query(ROW)
                .optional();
    }

    /**
     * The newest version of every built-in profile and, with a customer, of every profile of that
     * customer: the profiles a customer's projects may use and recommendations consider.
     */
    public List<ProfileRow> listLatestVisible(@Nullable UUID customerId) {
        return jdbc.sql("""
                        SELECT DISTINCT ON (customer_id, name) %s
                        FROM gata_extraction_profiles
                        WHERE customer_id IS NULL OR customer_id = CAST(:customerId AS uuid)
                        ORDER BY customer_id NULLS FIRST, name, version DESC
                        """.formatted(COLUMNS))
                .param("customerId", customerId)
                .query(ROW)
                .list();
    }

    /**
     * Serializes version numbering of one profile name until the transaction ends, so two saves of
     * the same name cannot both take the same next version.
     */
    public void lockName(@Nullable UUID customerId, String name) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", "gata_extraction_profiles:" + customerId + ":" + name)
                .query((rs, n) -> 1)
                .single();
    }

    /** Inserts the next version of the name; call {@link #lockName} first in the same transaction. */
    public ProfileRow insertNextVersion(@Nullable UUID customerId, String name, String description, String source,
                                       String definitionJson, String sha256, boolean builtin) {
        return jdbc.sql("""
                        INSERT INTO gata_extraction_profiles (customer_id, name, version, description, source, definition,
                                                              sha256, builtin)
                        SELECT CAST(:customerId AS uuid), :name, coalesce(max(version), 0) + 1, :description, :source,
                               CAST(:definition AS jsonb), :sha256, :builtin
                        FROM gata_extraction_profiles
                        WHERE customer_id IS NOT DISTINCT FROM CAST(:customerId AS uuid) AND name = :name
                        RETURNING %s
                        """.formatted(COLUMNS))
                .param("customerId", customerId)
                .param("name", name)
                .param("description", description)
                .param("source", source)
                .param("definition", definitionJson)
                .param("sha256", sha256)
                .param("builtin", builtin)
                .query(ROW)
                .single();
    }

    public boolean customerActive(UUID customerId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM gata_customers WHERE id = :id AND deleted_at IS NULL)")
                .param("id", customerId)
                .query(Boolean.class)
                .single();
    }

    /** The active project's customer, if the project exists and neither is soft deleted. */
    public Optional<UUID> projectCustomer(UUID projectId) {
        return jdbc.sql("""
                        SELECT p.customer_id
                        FROM gata_projects p
                        JOIN gata_customers c ON c.id = p.customer_id
                        WHERE p.id = :projectId AND p.deleted_at IS NULL AND c.deleted_at IS NULL
                        """)
                .param("projectId", projectId)
                .query(UUID.class)
                .optional();
    }

    /** The project's candidate profile versions, oldest first; empty when every visible profile may be used. */
    public List<UUID> projectCandidates(UUID projectId) {
        return jdbc.sql("""
                        SELECT profile_id
                        FROM gata_project_extraction_profiles
                        WHERE project_id = :projectId
                        ORDER BY created, profile_id
                        """)
                .param("projectId", projectId)
                .query(UUID.class)
                .list();
    }

    public Optional<DocumentProfileContext> documentProfileContext(UUID documentId) {
        return jdbc.sql("""
                        SELECT d.id AS document_id, d.extraction_profile_id AS document_profile,
                               p.id AS project_id, p.customer_id
                        FROM gata_documents d
                        JOIN gata_projects p ON p.id = d.project_id
                        WHERE d.id = :documentId
                        """)
                .param("documentId", documentId)
                .query((rs, n) -> documentContext(rs))
                .optional();
    }

    public Optional<RunProfileContext> runProfileContext(UUID runId) {
        return jdbc.sql("""
                        SELECT r.extraction_profile_id AS run_profile, d.id AS document_id,
                               d.extraction_profile_id AS document_profile, p.id AS project_id, p.customer_id
                        FROM gata_ingestion_runs r
                        JOIN gata_document_versions v ON v.id = r.version_id
                        JOIN gata_documents d ON d.id = v.document_id
                        JOIN gata_projects p ON p.id = d.project_id
                        WHERE r.id = :runId
                        """)
                .param("runId", runId)
                .query((rs, n) -> new RunProfileContext(rs.getObject("run_profile", UUID.class), documentContext(rs)))
                .optional();
    }

    /**
     * Documents of the project whose latest run with MinerU output finished step 200, newest first.
     * These are the samples a recommendation scores profiles on.
     */
    public List<ParsedDocument> parsedDocuments(UUID projectId, int limit) {
        return jdbc.sql("""
                        SELECT document_id, original_filename, run_id, object_prefix
                        FROM (
                            SELECT DISTINCT ON (d.id) d.id AS document_id, d.original_filename, r.id AS run_id,
                                   r.object_prefix, r.created
                            FROM gata_documents d
                            JOIN gata_document_versions v ON v.document_id = d.id
                            JOIN gata_ingestion_runs r ON r.version_id = v.id
                            WHERE d.project_id = :projectId
                              AND EXISTS (SELECT 1 FROM gata_ingestion_step_log l
                                          WHERE l.run_id = r.id AND l.step = :parseStep AND l.status = 'DONE')
                            ORDER BY d.id, v.version_no DESC, r.run_no DESC
                        ) latest
                        ORDER BY created DESC
                        LIMIT :limit
                        """)
                .param("projectId", projectId)
                .param("limit", limit)
                .param("parseStep", Step.PARSE_MINERU.id())
                .query(PARSED)
                .list();
    }

    /** The document's latest run whose MinerU output is stored, with the document's project. */
    public Optional<ParsedDocument> parsedDocument(UUID documentId) {
        return jdbc.sql("""
                        SELECT d.id AS document_id, d.original_filename, r.id AS run_id, r.object_prefix
                        FROM gata_documents d
                        JOIN gata_document_versions v ON v.document_id = d.id
                        JOIN gata_ingestion_runs r ON r.version_id = v.id
                        WHERE d.id = :documentId
                          AND EXISTS (SELECT 1 FROM gata_ingestion_step_log l
                                      WHERE l.run_id = r.id AND l.step = :parseStep AND l.status = 'DONE')
                        ORDER BY v.version_no DESC, r.run_no DESC
                        LIMIT 1
                        """)
                .param("documentId", documentId)
                .param("parseStep", Step.PARSE_MINERU.id())
                .query(PARSED)
                .optional();
    }

    public Optional<UUID> documentProject(UUID documentId) {
        return jdbc.sql("SELECT project_id FROM gata_documents WHERE id = :documentId")
                .param("documentId", documentId)
                .query(UUID.class)
                .optional();
    }

    private static final RowMapper<ProfileRow> ROW = (rs, n) -> new ProfileRow(
            rs.getObject("id", UUID.class), rs.getObject("customer_id", UUID.class), rs.getString("name"),
            rs.getInt("version"), rs.getString("description") == null ? "" : rs.getString("description"),
            rs.getString("source"), rs.getString("sha256"), rs.getBoolean("builtin"),
            instant(rs.getTimestamp("created")));

    private static final RowMapper<ParsedDocument> PARSED = (rs, n) -> new ParsedDocument(
            rs.getObject("document_id", UUID.class), rs.getString("original_filename"),
            rs.getObject("run_id", UUID.class), rs.getString("object_prefix"));

    private static DocumentProfileContext documentContext(ResultSet rs) throws SQLException {
        return new DocumentProfileContext(rs.getObject("document_id", UUID.class),
                rs.getObject("document_profile", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("customer_id", UUID.class));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
