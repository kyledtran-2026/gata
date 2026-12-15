package net.peaxy.gata.core.release.source;

import net.peaxy.gata.core.release.Channel;
import net.peaxy.gata.core.release.ReleaseName;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A release a source offers, as the sync API lists it (format section 9): enough to choose one and
 * to check the downloaded file before it is opened.
 *
 * @param size   package size in bytes
 * @param sha256 SHA-256 of the package file
 * @param keyId  key that signed the manifest; null when unsigned
 */
public record ReleaseRef(UUID releaseId, String name, int sequence, Channel channel, boolean complete,
                         Instant createdAt, String formatVersion, String spaceFingerprint, long size, String sha256,
                         @Nullable String keyId) {

    public ReleaseRef {
        Objects.requireNonNull(releaseId, "releaseId");
        Objects.requireNonNull(channel, "channel");
        ReleaseName.parse(name);
        if (size <= 0 || sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("A release offers its size and SHA-256");
        }
    }

    /** The package file name, as GATA-IN names it. */
    public String fileName() {
        return ReleaseName.parse(name).fileName();
    }
}
