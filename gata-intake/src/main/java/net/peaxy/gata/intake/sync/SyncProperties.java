package net.peaxy.gata.intake.sync;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code gata.sync.*}.
 *
 * @param allowInsecure      serve the sync API over plain HTTP; development only, the key is a bearer secret
 * @param lastUsedResolution how often at most a key's last_used_at is written, so polling does not write on every request
 */
@ConfigurationProperties("gata.sync")
public record SyncProperties(boolean allowInsecure, Duration lastUsedResolution) {

    public SyncProperties {
        lastUsedResolution = lastUsedResolution == null ? Duration.ofMinutes(1) : lastUsedResolution;
    }
}
