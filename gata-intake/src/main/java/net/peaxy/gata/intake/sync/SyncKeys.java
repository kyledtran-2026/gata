package net.peaxy.gata.intake.sync;

import net.peaxy.gata.core.util.Hashes;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * The text form of sync keys: {@code gsk_} and the base64url form of 32 random bytes. The prefix
 * makes a leaked key easy to find in logs and repositories; 256 random bits leave nothing to guess,
 * so a plain SHA-256 is enough to store (no slow password hash).
 */
public final class SyncKeys {

    static final String PREFIX = "gsk_";
    static final int RANDOM_BYTES = 32;
    /** gsk_ and 43 base64url characters (32 bytes without padding). */
    private static final Pattern FORM = Pattern.compile("gsk_[A-Za-z0-9_-]{43}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private SyncKeys() {
    }

    public static String generate() {
        byte[] bytes = new byte[RANDOM_BYTES];
        RANDOM.nextBytes(bytes);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Whether the text has a key's form; anything else is refused without a database lookup. */
    public static boolean looksLikeKey(String text) {
        return text != null && FORM.matcher(text).matches();
    }

    public static String sha256(String key) {
        return Hashes.sha256Hex(key);
    }

    /** The first 8 characters, gsk_ and 4 more: enough to tell keys apart in lists, nothing to guess with. */
    public static String prefix(String key) {
        return key.substring(0, PREFIX.length() + 4);
    }
}
