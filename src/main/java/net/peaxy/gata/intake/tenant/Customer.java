package net.peaxy.gata.intake.tenant;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.util.Map;

/** Top-level tenant (row of gata_customers). */
@Entity
@Table(name = "gata_customers")
public class Customer extends TenantEntity {

    protected Customer() {
        // for JPA
    }

    public Customer(String name, String description, Map<String, Object> metadata) {
        super(name, description, metadata);
    }
}
