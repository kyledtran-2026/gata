package net.peaxy.gata.intake.release;

import net.peaxy.gata.core.release.Channel;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.UUID;

/** A PUBLISHED release as the sync API lists it: enough for a client to choose and verify a download. */
public record PublishedRelease(UUID releaseId, String name, int sequence, Channel channel, boolean complete,
                               Instant createdAt, String formatVersion, String spaceFingerprint, long size,
                               String sha256, @Nullable String keyId) {
}
