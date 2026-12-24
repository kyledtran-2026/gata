package net.peaxy.gata.intake.tenant;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.hibernate.annotations.DynamicUpdate;

import java.util.Map;

/**
 * Top-level tenant (row of gata_customers).
 *
 * <p>{@code @DynamicUpdate}: an UPDATE writes only the changed columns, so a rename that read the row
 * before it was disabled or deleted does not write the old state back.
 */
@Entity
@DynamicUpdate
@Table(name = "gata_customers")
public class Customer extends TenantEntity {

    protected Customer() {
        // for JPA
    }

    public Customer(String name, String description, Map<String, Object> metadata) {
        super(name, description, metadata);
    }
}
