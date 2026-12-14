package net.peaxy.gata.core.release;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Argument checks shared by the release records. The records check what a single value can
 * prove; checks across records (references, counts, hashes of entries) are the validator's.
 */
final class Require {

    static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");
    /** The pattern gata_customers.object_name and gata_projects.object_name are checked against. */
    static final Pattern OBJECT_NAME = Pattern.compile("[a-z0-9][a-z0-9._-]*");

    private Require() {
    }

    static <T> T nonNull(T value, String name) {
        return Objects.requireNonNull(value, () -> name + " is required");
    }

    /** Not null and not blank. The value is kept as given: hashes are computed over it. */
    static String text(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    /** Not null; may be empty (the root section's heading, a chunk without header). */
    static String present(String value, String name) {
        return nonNull(value, name);
    }

    static String sha256(String value, String name) {
        if (value == null || !SHA256_HEX.matcher(value).matches()) {
            throw new IllegalArgumentException(name + " must be 64 lowercase hex characters");
        }
        return value;
    }

    static String objectName(String value, String name) {
        if (value == null || !OBJECT_NAME.matcher(value).matches()) {
            throw new IllegalArgumentException(name + " must match " + OBJECT_NAME + ": " + value);
        }
        return value;
    }

    static int positive(int value, String name) {
        if (value < 1) {
            throw new IllegalArgumentException(name + " must be at least 1, not " + value);
        }
        return value;
    }

    static int nonNegative(int value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must not be negative, not " + value);
        }
        return value;
    }

    /** An absent list reads as empty, so optional lists need no null checks downstream. */
    static <T> List<T> list(List<T> value) {
        return value == null ? List.of() : List.copyOf(value);
    }

    static void pages(int first, int last, String what) {
        nonNegative(first, what + " firstPageIdx");
        if (last < first) {
            throw new IllegalArgumentException(what + " lastPageIdx " + last + " is before firstPageIdx " + first);
        }
    }
}
