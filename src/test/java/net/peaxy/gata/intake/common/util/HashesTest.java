package net.peaxy.gata.intake.common.util;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HashesTest {

    /** FIPS 180-2 test vector. */
    static final String ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    @Test
    void hashesTextAsUtf8LowercaseHex() {
        assertEquals(ABC, Hashes.sha256Hex("abc"));
    }

    @Test
    void fileHashEqualsTextHash() throws Exception {
        Path file = Files.createTempFile("hashes", ".txt");
        try {
            Files.writeString(file, "abc");
            assertEquals(ABC, Hashes.sha256Hex(file));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void nonAsciiIsHashedAsUtf8() {
        // "°" is two bytes in UTF-8; Postgres' sha256(convert_to('45°', 'UTF8')) gives the same.
        assertEquals(Hashes.sha256Hex(new byte[]{'4', '5', (byte) 0xC2, (byte) 0xB0}), Hashes.sha256Hex("45°"));
    }
}
