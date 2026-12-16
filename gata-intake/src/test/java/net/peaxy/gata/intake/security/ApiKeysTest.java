package net.peaxy.gata.intake.security;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiKeysTest {

    @Test
    void generatedKeysHaveTheirForm() {
        String key = ApiKeys.generate();
        assertTrue(key.startsWith("gak_"));
        assertEquals(4 + 43, key.length());
        assertTrue(ApiKeys.looksLikeKey(key));
    }

    @Test
    void otherTextIsNotAKey() {
        assertFalse(ApiKeys.looksLikeKey(null));
        assertFalse(ApiKeys.looksLikeKey(""));
        assertFalse(ApiKeys.looksLikeKey("gsk_" + "a".repeat(43)), "a sync key is not an API key");
        assertFalse(ApiKeys.looksLikeKey("gak_" + "a".repeat(42)));
        assertFalse(ApiKeys.looksLikeKey("gak_" + "a".repeat(44)));
        assertFalse(ApiKeys.looksLikeKey("gak_" + "a".repeat(42) + "="), "no padding, no other characters");
        assertFalse(ApiKeys.looksLikeKey("my-configured-platform-key"));
    }

    @Test
    void hashIsLowercaseHexOfTheText() {
        String key = ApiKeys.generate();
        String hash = ApiKeys.sha256(key);
        assertTrue(hash.matches("[0-9a-f]{64}"));
        assertEquals(hash, ApiKeys.sha256(key));
        assertNotEquals(hash, ApiKeys.sha256(ApiKeys.generate()));
        // Known vector, so a change of the hash function cannot pass unnoticed.
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", ApiKeys.sha256("abc"));
    }

    @Test
    void prefixIsGakAndEightCharacters() {
        String key = ApiKeys.generate();
        String prefix = ApiKeys.prefix(key);
        assertEquals(12, prefix.length());
        assertTrue(key.startsWith(prefix));
        assertThrows(IllegalArgumentException.class, () -> ApiKeys.prefix("not-a-key"));
    }

    @Test
    void keysDoNotRepeat() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 10_000; i++) {
            assertTrue(seen.add(ApiKeys.generate()));
        }
    }
}
