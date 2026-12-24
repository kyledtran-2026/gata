package net.peaxy.gata.intake.tenant;

import net.peaxy.gata.intake.tenant.TenantResponses.TenantEventResponse;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * gata_tenant_events: the audit history of customers and projects being disabled, enabled, and
 * deleted. Rows are only added; the database refuses to change one.
 */
@Repository
public class TenantEventRepository {

    private final JdbcClient jdbc;

    public TenantEventRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Records one change. {@code MANDATORY}: it runs in the transaction that makes the change, so
     * there is never a change without its event, or an event of a change that rolled back.
     *
     * @param projectId  null when the change is to the customer itself
     * @param actor      reference of the calling key
     * @param remoteAddr client address of the request
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(TenantEvent event, UUID customerId, @Nullable UUID projectId, String actor,
                       @Nullable String remoteAddr, @Nullable String note) {
        jdbc.sql("""
                        INSERT INTO gata_tenant_events (customer_id, project_id, event, actor, remote_addr, note)
                        VALUES (:customerId, CAST(:projectId AS uuid), :event, :actor, CAST(:remoteAddr AS inet), :note)
                        """)
                .param("customerId", customerId)
                .param("projectId", projectId)
                .param("event", event.code())
                .param("actor", actor)
                .param("remoteAddr", remoteAddr)
                .param("note", note)
                .update();
    }

    /**
     * The newest events of a customer and its projects, or of every customer. Deleted customers and
     * projects are included: their history is what an audit asks for.
     *
     * @param customerId null for every customer
     */
    public List<TenantEventResponse> list(@Nullable UUID customerId, int limit) {
        return jdbc.sql("""
                        SELECT e.id, e.customer_id, c.name AS customer, e.project_id, p.name AS project, e.event,
                               e.actor, host(e.remote_addr) AS remote_addr, e.note, e.created
                        FROM gata_tenant_events e
                        JOIN gata_customers c ON c.id = e.customer_id
                        LEFT JOIN gata_projects p ON p.id = e.project_id
                        WHERE CAST(:customerId AS uuid) IS NULL OR e.customer_id = CAST(:customerId AS uuid)
                        ORDER BY e.created DESC, e.id DESC
                        LIMIT :limit
                        """)
                .param("customerId", customerId)
                .param("limit", limit)
                .query((rs, n) -> new TenantEventResponse(rs.getObject("id", UUID.class),
                        TenantEvent.valueOf(rs.getString("event")), rs.getObject("customer_id", UUID.class),
                        rs.getString("customer"), rs.getObject("project_id", UUID.class), rs.getString("project"),
                        rs.getString("actor"), rs.getString("remote_addr"), rs.getString("note"),
                        rs.getTimestamp("created").toInstant()))
                .list();
    }
}
