package net.peaxy.gata.intake.security;

import net.peaxy.gata.core.util.Hashes;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * The text form of stored API keys: {@code gak_} and the base64url form of 32 random bytes. Same
 * shape as sync keys ({@code gsk_}) with a different prefix, so a leaked key says which kind it is
 * and secret scanners can tell them apart.
 *
 * <p>256 random bits leave nothing to guess, so a plain SHA-256 is enough to store. A slow password
 * hash (bcrypt, argon2) only protects low-entropy secrets, and would add tens of milliseconds to
 * every request, since every request looks its key up.
 */
public final class ApiKeys {

    static final String PREFIX = "gak_";
    static final int RANDOM_BYTES = 32;
    /** Characters after gak_ kept as the display prefix. */
    static final int PREFIX_CHARS = 8;
    /** gak_ and 43 base64url characters (32 bytes without padding). */
    private static final Pattern FORM = Pattern.compile("gak_[A-Za-z0-9_-]{43}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private ApiKeys() {
    }

    public static String generate() {
        byte[] bytes = new byte[RANDOM_BYTES];
        RANDOM.nextBytes(bytes);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Whether the text has a stored key's form; anything else is refused without a database lookup. */
    public static boolean looksLikeKey(String text) {
        return text != null && FORM.matcher(text).matches();
    }

    /** Lowercase hex SHA-256 of the key text, as stored in gata_api_keys.key_sha256. */
    public static String sha256(String key) {
        return Hashes.sha256Hex(key);
    }

    /** gak_ and the next 8 characters: enough to tell keys apart in lists, nothing to guess with. */
    public static String prefix(String key) {
        if (!looksLikeKey(key)) {
            throw new IllegalArgumentException("Not an API key");
        }
        return key.substring(0, PREFIX.length() + PREFIX_CHARS);
    }
}
