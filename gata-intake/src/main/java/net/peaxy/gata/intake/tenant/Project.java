package net.peaxy.gata.intake.tenant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.hibernate.annotations.DynamicUpdate;

import java.util.Map;
import java.util.UUID;

/**
 * A group of documents for one customer (row of gata_projects).
 *
 * <p>The customer is held as an id, not a {@code @ManyToOne}: nothing here navigates from a project
 * to its customer except to build object keys, and a plain column avoids lazy-loading surprises.
 *
 * <p>{@code @DynamicUpdate}: an UPDATE writes only the changed columns, so a rename that read the row
 * before it was disabled or deleted does not write the old state back.
 */
@Entity
@DynamicUpdate
@Table(name = "gata_projects")
public class Project extends TenantEntity {

    @Column(name = "customer_id", nullable = false, updatable = false)
    private UUID customerId;

    protected Project() {
        // for JPA
    }

    public Project(UUID customerId, String name, String description, Map<String, Object> metadata) {
        super(name, description, metadata);
        this.customerId = customerId;
    }

    public UUID getCustomerId() {
        return customerId;
    }
}
