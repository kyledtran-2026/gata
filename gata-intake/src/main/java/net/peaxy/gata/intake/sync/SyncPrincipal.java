package net.peaxy.gata.intake.sync;

import java.util.UUID;

/** Who a sync request is: the key, and the only project it opens. */
public record SyncPrincipal(UUID keyId, UUID projectId) {
}
