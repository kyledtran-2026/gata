package net.peaxy.gata.intake.source;

import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** A live gata_sources row. */
public record SourceRow(UUID id, UUID projectId, SourceType type, String name, Map<String, Object> config,
                        @Nullable String secretRef, @Nullable Duration syncInterval, @Nullable Instant nextSyncAt,
                        @Nullable String lockedBy, @Nullable Instant leaseExpiresAt, Instant created, Instant updated) {

    /** A sync holds the source now: its lease has not expired. */
    public boolean syncing(Instant now) {
        return lockedBy != null && leaseExpiresAt != null && leaseExpiresAt.isAfter(now);
    }
}
