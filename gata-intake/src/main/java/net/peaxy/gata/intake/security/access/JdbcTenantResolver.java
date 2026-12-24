package net.peaxy.gata.intake.security.access;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/**
 * Finds a resource's owner with one indexed query per resource type (docs/intake/tenancy-readiness.md,
 * R1). Every join is a primary-key lookup. Soft-deleted customers and projects resolve to empty,
 * so their resources are 404 like missing ones.
 */
@Repository
public class JdbcTenantResolver implements TenantResolver {

    /**
     * Owner of a project-owned resource: {@code from} lists the resource's table and any tables
     * between it and its project, {@code projectColumn} names the project id, {@code idColumn} the
     * resource id the path names.
     */
    private static final String PROJECT_OWNED = """
            SELECT p.customer_id, p.id AS project_id
            FROM %s
            JOIN gata_projects p ON p.id = %s
            JOIN gata_customers c ON c.id = p.customer_id
            WHERE %s = :id AND p.deleted_at IS NULL AND c.deleted_at IS NULL
            """;

    /** Owner of a customer-owned or shared resource; a NULL customer_id is a built-in (shared). */
    private static final String CUSTOMER_OR_SHARED = """
            SELECT x.customer_id, CAST(NULL AS uuid) AS project_id
            FROM %s x
            LEFT JOIN gata_customers c ON c.id = x.customer_id
            WHERE x.id = :id AND (x.customer_id IS NULL OR c.deleted_at IS NULL)
            """;

    private final JdbcClient jdbc;

    public JdbcTenantResolver(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Owner> owner(ResourceType type, UUID id) {
        return jdbc.sql(sql(type))
                .param("id", id)
                .query((rs, n) -> owner(rs.getObject("customer_id", UUID.class), rs.getObject("project_id", UUID.class)))
                .optional();
    }

    @Override
    public Optional<ResourceType> disabledBy(Owner owner) {
        return switch (owner) {
            case Owner.Shared s -> Optional.empty();
            case Owner.OfCustomer o -> jdbc.sql("SELECT id FROM gata_customers WHERE id = :id AND disabled_at IS NOT NULL")
                    .param("id", o.customerId())
                    .query(UUID.class)
                    .optional()
                    .map(id -> ResourceType.CUSTOMER);
            case Owner.OfProject o -> jdbc.sql("""
                            SELECT c.disabled_at IS NOT NULL AS customer_disabled
                            FROM gata_projects p
                            JOIN gata_customers c ON c.id = p.customer_id
                            WHERE p.id = :id AND (p.disabled_at IS NOT NULL OR c.disabled_at IS NOT NULL)
                            """)
                    .param("id", o.projectId())
                    .query(Boolean.class)
                    .optional()
                    .map(customer -> customer ? ResourceType.CUSTOMER : ResourceType.PROJECT);
        };
    }

    static String sql(ResourceType type) {
        return switch (type) {
            case CUSTOMER -> """
                    SELECT id AS customer_id, CAST(NULL AS uuid) AS project_id
                    FROM gata_customers
                    WHERE id = :id AND deleted_at IS NULL
                    """;
            case PROJECT -> """
                    SELECT p.customer_id, p.id AS project_id
                    FROM gata_projects p
                    JOIN gata_customers c ON c.id = p.customer_id
                    WHERE p.id = :id AND p.deleted_at IS NULL AND c.deleted_at IS NULL
                    """;
            case DOCUMENT -> PROJECT_OWNED.formatted("gata_documents d", "d.project_id", "d.id");
            case RUN -> PROJECT_OWNED.formatted("""
                    gata_ingestion_runs r
                    JOIN gata_document_versions v ON v.id = r.version_id
                    JOIN gata_documents d ON d.id = v.document_id""", "d.project_id", "r.id");
            // gata_chunks carries project_id itself (copied for the search indexes).
            case CHUNK -> PROJECT_OWNED.formatted("gata_chunks x", "x.project_id", "x.id");
            case IMAGE -> PROJECT_OWNED.formatted("""
                    gata_images i
                    JOIN gata_ingestion_runs r ON r.id = i.ingestion_run_id
                    JOIN gata_document_versions v ON v.id = r.version_id
                    JOIN gata_documents d ON d.id = v.document_id""", "d.project_id", "i.id");
            case SOURCE -> PROJECT_OWNED.formatted("gata_sources s", "s.project_id", "s.id");
            case SYNC -> PROJECT_OWNED.formatted("""
                    gata_source_syncs y
                    JOIN gata_sources s ON s.id = y.source_id""", "s.project_id", "y.id");
            case RELEASE -> PROJECT_OWNED.formatted("gata_releases x", "x.project_id", "x.id");
            case LEARNING_SESSION -> PROJECT_OWNED.formatted("gata_learning_sessions x", "x.project_id", "x.id");
            case EXTRACTION_PROFILE -> CUSTOMER_OR_SHARED.formatted("gata_extraction_profiles");
            case QUESTION_PROFILE -> CUSTOMER_OR_SHARED.formatted("gata_question_profiles");
            case API_KEY -> """
                    SELECT k.customer_id, CAST(NULL AS uuid) AS project_id
                    FROM gata_api_keys k
                    JOIN gata_customers c ON c.id = k.customer_id
                    WHERE k.id = :id AND c.deleted_at IS NULL
                    """;
        };
    }

    private static Owner owner(UUID customerId, UUID projectId) {
        if (customerId == null) {
            return new Owner.Shared();
        }
        return projectId == null ? new Owner.OfCustomer(customerId) : new Owner.OfProject(customerId, projectId);
    }
}
