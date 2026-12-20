package net.peaxy.gata.intake.release;

import net.peaxy.gata.core.release.Channel;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.UUID;

/** A gata_releases row as the API shows it; the manifest is returned whole by GET /releases/{id}. */
public record ReleaseRow(UUID id, UUID projectId, int sequence, String name, Channel channel, ReleaseStatus status,
                         @Nullable Boolean complete, String spaceFingerprint, String buildVersion,
                         @Nullable String packageKey, @Nullable Long packageSize, @Nullable String packageSha256,
                         @Nullable String keyId, @Nullable String error, Instant created, @Nullable Instant finishedAt,
                         @Nullable Instant publishedAt, @Nullable Instant retiredAt) {

    /** The package file name, the last part of the object key. */
    public @Nullable String fileName() {
        return packageKey == null ? null : packageKey.substring(packageKey.lastIndexOf('/') + 1);
    }
}
