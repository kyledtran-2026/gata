package net.peaxy.gata.intake.tenant;

import net.peaxy.gata.intake.security.access.AccessGuard;
import net.peaxy.gata.intake.security.keys.ApiKeyAdminStore;
import net.peaxy.gata.intake.security.keys.ApiKeyAdminStore.AdminEvent;
import net.peaxy.gata.intake.security.keys.RevokeReason;
import net.peaxy.gata.intake.sync.SyncKeyRepository;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

/**
 * Revokes the credentials of a customer or project being deleted: its API keys, with an event each,
 * and its sync keys. The keys are revoked rather than deleted, so who created and used them stays
 * known until the owner is purged.
 *
 * <p>{@code MANDATORY}: it runs only inside the transaction that soft deletes the owner, so there is
 * never a deleted owner with live keys, or a live owner whose keys were revoked by a delete that
 * rolled back. A key created at the same moment can still commit after the delete; authentication
 * checks the owner too, so it is refused.
 */
@Component
public class TenantKeyRevoker {

    /** How many keys a delete revoked, for the log. */
    public record Revoked(int apiKeys, int syncKeys) {
    }

    private final ApiKeyAdminStore apiKeys;
    private final SyncKeyRepository syncKeys;
    private final AccessGuard access;

    public TenantKeyRevoker(ApiKeyAdminStore apiKeys, SyncKeyRepository syncKeys, AccessGuard access) {
        this.apiKeys = apiKeys;
        this.syncKeys = syncKeys;
        this.access = access;
    }

    /** Every key of the customer: customer keys, project keys, and the sync keys of its projects. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Revoked ofCustomer(UUID customerId, @Nullable String remoteAddr) {
        return revoke(customerId, null, remoteAddr);
    }

    /** The project's own keys; customer keys keep reaching the customer's other projects. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Revoked ofProject(UUID customerId, UUID projectId, @Nullable String remoteAddr) {
        return revoke(customerId, projectId, remoteAddr);
    }

    private Revoked revoke(UUID customerId, @Nullable UUID projectId, @Nullable String remoteAddr) {
        String deleted = projectId == null ? "customer " + customerId : "project " + projectId;
        AdminEvent event = new AdminEvent(access.caller().keyRef(), remoteAddr,
                Map.of("reason", RevokeReason.OWNER_DELETED.code(), "deleted", deleted));
        return new Revoked(apiKeys.revokeOwned(customerId, projectId, event),
                syncKeys.revokeOwned(customerId, projectId));
    }
}
