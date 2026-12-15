package net.peaxy.gata.core.release.source;

import net.peaxy.gata.core.release.Channel;

import java.net.URI;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Where an install syncs from. The application binds these from its own configuration; the key
 * comes from a secret store or environment variable and is never logged ({@link #toString()}).
 *
 * @param baseUrl  GATA-IN's base URL, for example https://gata.example.com
 * @param channels the channels this install loads; empty means all
 * @param timeout  connect timeout, and the limit on waiting for a response's headers
 */
public record SyncSettings(URI baseUrl, UUID projectId, String key, Set<Channel> channels, Duration timeout) {

    public SyncSettings {
        Objects.requireNonNull(baseUrl, "baseUrl");
        Objects.requireNonNull(projectId, "projectId");
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("A sync key is required");
        }
        channels = channels == null || channels.isEmpty() ? EnumSet.allOf(Channel.class) : EnumSet.copyOf(channels);
        timeout = timeout == null ? Duration.ofSeconds(30) : timeout;
    }

    URI uri(String path) {
        String base = baseUrl.toString().replaceAll("/+$", "");
        return URI.create(base + "/api/v1/sync/projects/" + projectId + path);
    }

    @Override
    public String toString() {
        return "SyncSettings[baseUrl=" + baseUrl + ", projectId=" + projectId + ", key=" + key.substring(0, Math.min(8, key.length()))
                + "..., channels=" + channels + ", timeout=" + timeout + "]";
    }
}
