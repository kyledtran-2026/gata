package net.peaxy.gata.intake.sync;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SyncKeysTest {

    @Test
    void keysHaveTheirFormAndAreUnique() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String key = SyncKeys.generate();
            assertTrue(SyncKeys.looksLikeKey(key), key);
            assertEquals(47, key.length());
            assertTrue(seen.add(key));
        }
    }

    @Test
    void prefixAndHashMatchWhatTheDatabaseChecks() {
        String key = SyncKeys.generate();
        assertTrue(SyncKeys.prefix(key).matches("gsk_[A-Za-z0-9_-]{4}"), "gata_sync_keys_prefix_ck");
        assertTrue(SyncKeys.sha256(key).matches("[0-9a-f]{64}"), "gata_sync_keys_sha_ck");
    }

    @Test
    void refusesWhatIsNotAKey() {
        assertFalse(SyncKeys.looksLikeKey(null));
        assertFalse(SyncKeys.looksLikeKey(""));
        assertFalse(SyncKeys.looksLikeKey("gsk_short"));
        assertFalse(SyncKeys.looksLikeKey("xyz_" + "a".repeat(43)));
        assertFalse(SyncKeys.looksLikeKey("gsk_" + "a".repeat(42) + "="));
    }
}
