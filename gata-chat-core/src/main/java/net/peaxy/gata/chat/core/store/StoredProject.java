package net.peaxy.gata.chat.core.store;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * A project that has had a release loaded.
 *
 * @param activeReleaseId   the release searches use; null before the first switch
 * @param previousReleaseId what {@link ReleaseStore#rollback} returns to; null when there is none
 */
public record StoredProject(UUID id, String name, @Nullable UUID activeReleaseId, @Nullable UUID previousReleaseId) {
}
