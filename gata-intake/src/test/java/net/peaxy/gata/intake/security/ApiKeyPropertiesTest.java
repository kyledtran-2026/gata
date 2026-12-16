package net.peaxy.gata.intake.security;

import net.peaxy.gata.intake.security.ApiKeyProperties.ConfiguredKey;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiKeyPropertiesTest {

    private static final String KEY = "dev-platform-key";

    @Test
    void plainAndHashedEntriesBecomeTheSameDigest() {
        String hex = ApiKeys.sha256(KEY);
        ApiKeyProperties props = new ApiKeyProperties(List.of(KEY, "SHA256:" + hex.toUpperCase()), null);
        List<ConfiguredKey> keys = props.configuredKeys();
        assertEquals(2, keys.size());
        assertEquals("config[0]", keys.get(0).ref());
        assertEquals("config[1]", keys.get(1).ref());
        assertFalse(keys.get(0).hashed());
        assertTrue(keys.get(1).hashed());
        assertTrue(Arrays.equals(keys.get(0).sha256(), keys.get(1).sha256()));
        assertTrue(Arrays.equals(HexFormat.of().parseHex(hex), keys.get(0).sha256()));
    }

    @Test
    void blanksAndSpacesAreTolerated() {
        ApiKeyProperties props = new ApiKeyProperties(List.of(" a ", "", "b "), null);
        assertEquals(List.of("a", "b"), props.apiKeys());
        assertEquals("config[1]", props.configuredKeys().get(1).ref());
    }

    @Test
    void aMalformedHashFailsStartup() {
        ApiKeyProperties props = new ApiKeyProperties(List.of("sha256:abc"), null);
        assertThrows(IllegalArgumentException.class, props::configuredKeys);
    }

    @Test
    void keysAreNeverPrinted() {
        ApiKeyProperties props = new ApiKeyProperties(List.of(KEY), null);
        assertFalse(props.toString().contains(KEY));
        assertFalse(props.configuredKeys().getFirst().toString().contains(KEY));
    }

    @Test
    void digestsCannotBeChangedFromOutside() {
        ConfiguredKey key = new ApiKeyProperties(List.of(KEY), null).configuredKeys().getFirst();
        key.sha256()[0] ^= 1;
        assertTrue(Arrays.equals(HexFormat.of().parseHex(ApiKeys.sha256(KEY)), key.sha256()));
    }

    @Test
    void keySettingsHaveDefaultsAndAreChecked() {
        ApiKeyProperties.Keys defaults = new ApiKeyProperties(List.of(KEY), null).keys();
        assertEquals(Duration.ofDays(90), defaults.defaultLifetime());
        assertEquals(Duration.ofDays(365), defaults.maxLifetime());
        assertThrows(IllegalArgumentException.class, () -> new ApiKeyProperties.Keys(Duration.ofDays(400),
                Duration.ofDays(365), Duration.ofDays(14), Duration.ofMinutes(1), Duration.ofMinutes(1)));
        assertThrows(IllegalArgumentException.class, () -> new ApiKeyProperties.Keys(Duration.ofDays(90),
                Duration.ofDays(365), Duration.ZERO, Duration.ofMinutes(1), Duration.ofMinutes(1)));
    }
}
