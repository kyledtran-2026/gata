package net.peaxy.gata.intake.dev;

import net.peaxy.gata.intake.objectstore.ObjectKeys;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Hard deletes of customers and projects for {@link DevEnvController}.
 *
 * <p>Rows are found whether or not they are soft deleted, so a soft-deleted customer can be purged
 * too. The database cascades from the customer or project row to everything below it: projects,
 * documents, versions, runs, step log, images, settings, extraction profiles, and export jobs. Rows
 * that reference the customer's extraction profiles without a cascade (runs, project settings) belong
 * to the same customer's projects and are removed by the same statement, so the references are gone
 * when Postgres checks them at the end of the statement.
 *
 * <p>Each purge runs in one transaction that first locks the target's runs ({@code FOR UPDATE}). The
 * worker claims runs with {@code FOR UPDATE SKIP LOCKED}, so it cannot claim one of them while the
 * purge decides; a run a worker already holds is seen through its live lease and refuses the purge.
 */
@Repository
@ConditionalOnBooleanProperty(name = "gata.dev.api-enabled")
public class DevEnvRepository {

    /**
     * What a purge deleted, and where its objects are.
     *
     * @param objectPrefix the folder holding every object of the customer or project
     * @param exportKeys   finished export bundles, which live under the export prefix, not the folder
     */
    public record Purged(UUID id, String name, String objectPrefix, int projects, int documents, int runs,
                         List<String> exportKeys) {
    }

    private final JdbcClient jdbc;

    public DevEnvRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Purged purgeCustomer(UUID customerId) {
        Map<String, Object> customer = jdbc.sql("SELECT name, object_name FROM gata_customers WHERE id = :id FOR UPDATE")
                .param("id", customerId)
                .query()
                .listOfRows()
                .stream().findFirst()
                .orElseThrow(() -> new DevEnvException.NotFound("Customer", customerId));
        int runs = lockRuns("p.customer_id = :id", customerId, "Customer");
        int projects = count("SELECT count(*) FROM gata_projects WHERE customer_id = :id", customerId);
        int documents = count("""
                SELECT count(*) FROM gata_documents d JOIN gata_projects p ON p.id = d.project_id
                WHERE p.customer_id = :id""", customerId);
        List<String> exports = exportKeys("customer_id = :id", customerId);

        jdbc.sql("DELETE FROM gata_customers WHERE id = :id").param("id", customerId).update();
        return new Purged(customerId, (String) customer.get("name"),
                ObjectKeys.customerPrefix((String) customer.get("object_name")), projects, documents, runs, exports);
    }

    @Transactional
    public Purged purgeProject(UUID projectId) {
        Map<String, Object> project = jdbc.sql("""
                        SELECT p.name, p.object_name, c.object_name AS customer_object_name
                        FROM gata_projects p JOIN gata_customers c ON c.id = p.customer_id
                        WHERE p.id = :id
                        FOR UPDATE OF p""")
                .param("id", projectId)
                .query()
                .listOfRows()
                .stream().findFirst()
                .orElseThrow(() -> new DevEnvException.NotFound("Project", projectId));
        int runs = lockRuns("p.id = :id", projectId, "Project");
        int documents = count("SELECT count(*) FROM gata_documents WHERE project_id = :id", projectId);
        List<String> exports = exportKeys("project_id = :id", projectId);

        jdbc.sql("DELETE FROM gata_projects WHERE id = :id").param("id", projectId).update();
        return new Purged(projectId, (String) project.get("name"),
                ObjectKeys.projectPrefix((String) project.get("customer_object_name"), (String) project.get("object_name")),
                1, documents, runs, exports);
    }

    /**
     * Folders the database still knows, soft-deleted owners included: {@code customer/} for every
     * customer and {@code customer/project/} for every project. Anything else in the bucket, apart
     * from the staging and export prefixes, belongs to nothing.
     */
    public Set<String> knownFolders() {
        Set<String> folders = new HashSet<>();
        jdbc.sql("SELECT object_name FROM gata_customers")
                .query(String.class).list()
                .forEach(c -> folders.add(ObjectKeys.customerPrefix(c)));
        jdbc.sql("SELECT c.object_name AS customer, p.object_name AS project FROM gata_projects p JOIN gata_customers c ON c.id = p.customer_id")
                .query((rs, n) -> ObjectKeys.projectPrefix(rs.getString("customer"), rs.getString("project")))
                .list()
                .forEach(folders::add);
        return folders;
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Locks the target's runs and returns how many there are; refuses when a worker holds a live
     * lease on one. A RUNNING run whose lease has expired was abandoned by its worker and is deleted.
     */
    private int lockRuns(String where, UUID id, String kind) {
        List<Boolean> live = jdbc.sql("""
                        SELECT (r.step_status = 'RUNNING' AND r.lease_expires_at > now()) AS live
                        FROM gata_ingestion_runs r
                        JOIN gata_document_versions v ON v.id = r.version_id
                        JOIN gata_documents d ON d.id = v.document_id
                        JOIN gata_projects p ON p.id = d.project_id
                        WHERE %s
                        FOR UPDATE OF r""".formatted(where))
                .param("id", id)
                .query(Boolean.class)
                .list();
        int busy = (int) live.stream().filter(Boolean.TRUE::equals).count();
        if (busy > 0) {
            throw new DevEnvException.RunsInProgress(kind, id, busy);
        }
        return live.size();
    }

    private int count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Integer.class).single();
    }

    private List<String> exportKeys(String where, UUID id) {
        return jdbc.sql("SELECT object_key FROM gata_export_jobs WHERE object_key IS NOT NULL AND " + where)
                .param("id", id)
                .query(String.class)
                .list()
                .stream().distinct().collect(Collectors.toList());
    }
}
