package net.peaxy.gata.intake.source;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A gata_source_syncs row. */
public record SyncRow(UUID id, UUID sourceId, SyncTrigger trigger, SyncStatus status, boolean allowRetire,
                      String workerId, Instant startedAt, @Nullable Instant finishedAt, SyncCounts counts,
                      @Nullable String error, List<SyncFailure> failures) {
}
