package net.peaxy.gata.intake.common;

import java.security.SecureRandom;
import java.util.UUID;

/**
 * UUID version 7 (RFC 9562): a 48-bit Unix millisecond timestamp followed by random bits. This is
 * the layout Postgres 18's {@code uuidv7()} produces, so ids made here sort together with ids made
 * by the column defaults.
 *
 * <p>Customer and project ids are generated in Java rather than by the column default because
 * their object names contain the first 8 hex characters of the id, and the object name must be
 * known before the INSERT.
 */
public final class UuidV7 {

    private static final SecureRandom RANDOM = new SecureRandom();

    private UuidV7() {
    }

    public static UUID next() {
        long millis = System.currentTimeMillis();
        // 48 bits of timestamp, 4 bits of version (7), 12 random bits.
        long msb = (millis << 16) | 0x7000L | (RANDOM.nextInt() & 0x0FFF);
        // 2 bits of variant (10), 62 random bits.
        long lsb = (RANDOM.nextLong() & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
        return new UUID(msb, lsb);
    }
}
