package net.peaxy.gata.intake.common;

import java.text.Normalizer;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Builds object names: the immutable, path-safe names used in object store keys (Phase 1 design,
 * section 4.2). Every result matches the database check {@code ^[a-z0-9][a-z0-9._-]*$}.
 */
public final class ObjectNames {

    static final int MAX_LENGTH = 100;
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern UNSAFE = Pattern.compile("[^a-z0-9._-]");
    private static final Pattern REPEATED_UNDERSCORE = Pattern.compile("_{2,}");
    private static final Pattern EDGES = Pattern.compile("^[_.-]+|[_.-]+$");

    private ObjectNames() {
    }

    /** "Pump Manual (Rev B)" becomes "pump_manual_rev_b"; "Ölpumpe" becomes "olpumpe". */
    public static String normalize(String name) {
        String s = name == null ? "" : name;
        s = MARKS.matcher(Normalizer.normalize(s, Normalizer.Form.NFKD)).replaceAll("");
        s = s.toLowerCase(Locale.ROOT);
        s = UNSAFE.matcher(s).replaceAll("_");
        s = REPEATED_UNDERSCORE.matcher(s).replaceAll("_");
        s = EDGES.matcher(s).replaceAll("");
        if (s.length() > MAX_LENGTH) {
            s = EDGES.matcher(s.substring(0, MAX_LENGTH)).replaceAll("");
        }
        return s.isEmpty() ? "unnamed" : s;
    }

    /** Customer and project names: normalized name plus the first 8 hex characters of the id. */
    public static String forEntity(String displayName, UUID id) {
        return normalize(displayName) + "-" + id.toString().substring(0, 8);
    }

    /** Document names with a collision suffix: base, base-2, base-3, ... */
    public static String withSuffix(String base, int n) {
        return n <= 1 ? base : base + "-" + n;
    }
}
