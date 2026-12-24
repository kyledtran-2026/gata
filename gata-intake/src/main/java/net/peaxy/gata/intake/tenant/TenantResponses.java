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

    /**
     * One change to a customer or project, from gata_tenant_events.
     *
     * @param customer   the customer's name now
     * @param projectId  null when the change was to the customer itself
     * @param project    the project's name now; null as projectId
     * @param actor      key id or {@code config[n]}; null for a deletion made before events were kept
     * @param note       why it was disabled, when a reason was given
     */
    public record TenantEventResponse(UUID id, TenantEvent event, UUID customerId, String customer, UUID projectId,
                                      String project, String actor, String remoteAddr, String note, Instant created) {
    }

    /** {@code disabledAt} and {@code disabledNote} are null while the customer is enabled. */
    public record CustomerResponse(UUID id, String name, String objectName, String description,
                                   Map<String, Object> metadata, Instant created, Instant updated,
                                   TenantState state, Instant disabledAt, String disabledNote) {

        static CustomerResponse of(Customer c) {
            return new CustomerResponse(c.getId(), c.getName(), c.getObjectName(), c.getDescription(),
                    c.getMetadata(), c.getCreated(), c.getUpdated(),
                    c.isDisabled() ? TenantState.DISABLED : TenantState.ENABLED, c.getDisabledAt(), c.getDisabledNote());
        }
    }

    /**
     * @param state        DISABLED when the project itself is disabled, whatever its customer's state
     * @param disabledAt   when the project itself was disabled; null also for CUSTOMER_DISABLED
     * @param disabledNote as disabledAt
     */
    public record ProjectResponse(UUID id, UUID customerId, String name, String objectName, String description,
                                  Map<String, Object> metadata, Instant created, Instant updated,
                                  TenantState state, Instant disabledAt, String disabledNote) {

        static ProjectResponse of(Project p, Customer customer) {
            TenantState state = p.isDisabled() ? TenantState.DISABLED
                    : customer.isDisabled() ? TenantState.CUSTOMER_DISABLED : TenantState.ENABLED;
            return new ProjectResponse(p.getId(), p.getCustomerId(), p.getName(), p.getObjectName(),
                    p.getDescription(), p.getMetadata(), p.getCreated(), p.getUpdated(), state, p.getDisabledAt(),
                    p.getDisabledNote());
        }
    }
}
