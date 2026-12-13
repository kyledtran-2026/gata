package net.peaxy.gata.intake.tenant;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Response bodies. Entities are never serialized directly, so the API shape does not change when
 * a column is added, and deleted_at and other internal fields stay out of it.
 */
public final class TenantResponses {

    private TenantResponses() {
    }

    public record CustomerResponse(UUID id, String name, String objectName, String description,
                                   Map<String, Object> metadata, Instant created, Instant updated) {

        static CustomerResponse of(Customer c) {
            return new CustomerResponse(c.getId(), c.getName(), c.getObjectName(), c.getDescription(),
                    c.getMetadata(), c.getCreated(), c.getUpdated());
        }
    }

    public record  ProjectResponse(UUID id, UUID customerId, String name, String objectName, String description,
                                  Map<String, Object> metadata, Instant created, Instant updated) {

        static ProjectResponse of(Project p) {
            return new ProjectResponse(p.getId(), p.getCustomerId(), p.getName(), p.getObjectName(),
                    p.getDescription(), p.getMetadata(), p.getCreated(), p.getUpdated());
        }
    }
}
