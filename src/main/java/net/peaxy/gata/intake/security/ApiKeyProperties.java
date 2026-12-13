package net.peaxy.gata.intake.security;

import jakarta.validation.constraints.NotEmpty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.List;

/**
 * API keys accepted in the X-API-Key header ({@code gata.security.api-keys}, a comma-separated list).
 * More than one key allows a new key to be rolled out before the old one is removed.
 */
@Validated
@ConfigurationProperties("gata.security")
public record ApiKeyProperties(@NotEmpty List<String> apiKeys) {

    public ApiKeyProperties {
        // "key1, key2" and a trailing comma are tolerated.
        apiKeys = apiKeys == null ? List.of()
                : apiKeys.stream().map(String::strip).filter(k -> !k.isEmpty()).toList();
    }

    /** Never print the keys. */
    @Override
    public String toString() {
        return "ApiKeyProperties[apiKeys=" + apiKeys.size() + " configured]";
    }
}