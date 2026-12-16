package net.peaxy.gata.intake.security;

import jakarta.validation.constraints.NotEmpty;
import net.peaxy.gata.core.util.Hashes;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Settings under {@code gata.security}.
 *
 * <p>{@code api-keys} is a comma-separated list of platform keys, accepted in the X-API-Key header
 * and reaching everything. An entry is either the key itself or {@code sha256:<64 hex>}, the hash
 * of the key, so production configuration never has to contain a usable key. More than one entry
 * lets a new key be rolled out before the old one is removed. {@code scripts/new-api-key.ps1}
 * prints a new key and its {@code sha256:} line.
 *
 * <p>{@code keys.*} are the settings for stored customer and project keys.
 */
@Validated
@ConfigurationProperties("gata.security")
public record ApiKeyProperties(@NotEmpty List<String> apiKeys, @DefaultValue Keys keys) {

    static final String HASH_PREFIX = "sha256:";
    private static final Pattern HEX_64 = Pattern.compile("[0-9a-f]{64}");

    public ApiKeyProperties {
        // "key1, key2" and a trailing comma are tolerated.
        apiKeys = apiKeys == null ? List.of()
                : apiKeys.stream().map(String::strip).filter(k -> !k.isEmpty()).toList();
        keys = keys == null ? Keys.defaults() : keys;
    }

    /**
     * The platform keys as hashes, named {@code config[0]}, {@code config[1]}, ... by position.
     * An entry that starts with {@code sha256:} but is not 64 hex characters fails startup, rather
     * than becoming a plain key nobody can type.
     */
    public List<ConfiguredKey> configuredKeys() {
        List<ConfiguredKey> configured = new ArrayList<>(apiKeys.size());
        for (int i = 0; i < apiKeys.size(); i++) {
            String entry = apiKeys.get(i);
            String ref = "config[" + i + "]";
            if (entry.regionMatches(true, 0, HASH_PREFIX, 0, HASH_PREFIX.length())) {
                String hex = entry.substring(HASH_PREFIX.length()).strip().toLowerCase(Locale.ROOT);
                if (!HEX_64.matcher(hex).matches()) {
                    throw new IllegalArgumentException("gata.security.api-keys " + ref
                            + ": a sha256: entry needs 64 hex characters");
                }
                configured.add(new ConfiguredKey(ref, HexFormat.of().parseHex(hex), true));
            } else {
                configured.add(new ConfiguredKey(ref, HexFormat.of().parseHex(Hashes.sha256Hex(entry)), false));
            }
        }
        return List.copyOf(configured);
    }

    /** Never print the keys. */
    @Override
    public String toString() {
        return "ApiKeyProperties[apiKeys=" + apiKeys.size() + " configured, keys=" + keys + "]";
    }

    /**
     * Settings for stored keys ({@code gata.security.keys.*}).
     *
     * @param defaultLifetime    expiry of a created key when the request gives none
     * @param maxLifetime        latest expiry a create request may ask for
     * @param expiryWarning      how long before expiry responses carry Gata-Key-Expires
     * @param lastUsedResolution smallest interval between last_used_at writes for one key
     * @param eventResolution    smallest interval between throttled events (refusals, platform use) for one key
     */
    public record Keys(@DefaultValue("P90D") Duration defaultLifetime,
                       @DefaultValue("P365D") Duration maxLifetime,
                       @DefaultValue("P14D") Duration expiryWarning,
                       @DefaultValue("PT1M") Duration lastUsedResolution,
                       @DefaultValue("PT1M") Duration eventResolution) {

        public Keys {
            requirePositive("default-lifetime", defaultLifetime);
            requirePositive("max-lifetime", maxLifetime);
            requirePositive("expiry-warning", expiryWarning);
            requirePositive("last-used-resolution", lastUsedResolution);
            requirePositive("event-resolution", eventResolution);
            if (defaultLifetime.compareTo(maxLifetime) > 0) {
                throw new IllegalArgumentException("gata.security.keys.default-lifetime (" + defaultLifetime
                        + ") is longer than max-lifetime (" + maxLifetime + ")");
            }
        }

        public static Keys defaults() {
            return new Keys(Duration.ofDays(90), Duration.ofDays(365), Duration.ofDays(14),
                    Duration.ofMinutes(1), Duration.ofMinutes(1));
        }

        private static void requirePositive(String name, Duration value) {
            if (value == null || value.isNegative() || value.isZero()) {
                throw new IllegalArgumentException("gata.security.keys." + name + " must be a positive duration");
            }
        }
    }

    /**
     * One platform key, as the SHA-256 of its text.
     *
     * @param ref    {@code config[n]}: how logs and events name it
     * @param sha256 the 32-byte digest; compared in constant time
     * @param hashed whether configuration held the hash ({@code sha256:}) rather than the key
     */
    public record ConfiguredKey(String ref, byte[] sha256, boolean hashed) {

        public ConfiguredKey {
            if (sha256 == null || sha256.length != 32) {
                throw new IllegalArgumentException("A SHA-256 digest has 32 bytes");
            }
            sha256 = sha256.clone();
        }

        @Override
        public byte[] sha256() {
            return sha256.clone();
        }

        @Override
        public String toString() {
            return "ConfiguredKey[" + ref + (hashed ? ", sha256" : ", plain") + "]";
        }
    }
}
