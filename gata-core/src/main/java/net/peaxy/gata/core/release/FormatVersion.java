package net.peaxy.gata.core.release;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Comparator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Semantic version of a package format, written as {@code "1.0.0"}. Within a major version fields
 * are only added, so a reader reads every package of its own major version and refuses others.
 */
public record FormatVersion(int major, int minor, int patch) implements Comparable<FormatVersion> {

    private static final Pattern FORM = Pattern.compile("(0|[1-9]\\d{0,8})\\.(0|[1-9]\\d{0,8})\\.(0|[1-9]\\d{0,8})");
    private static final Comparator<FormatVersion> ORDER = Comparator.comparingInt(FormatVersion::major)
            .thenComparingInt(FormatVersion::minor).thenComparingInt(FormatVersion::patch);

    public FormatVersion {
        Require.nonNegative(major, "major");
        Require.nonNegative(minor, "minor");
        Require.nonNegative(patch, "patch");
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static FormatVersion parse(String text) {
        Matcher m = text == null ? null : FORM.matcher(text);
        if (m == null || !m.matches()) {
            throw new IllegalArgumentException("Not a format version (major.minor.patch): " + text);
        }
        return new FormatVersion(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                Integer.parseInt(m.group(3)));
    }

    /** Whether a reader of this version can read a package written as {@code written}. */
    public boolean canRead(FormatVersion written) {
        return major == written.major;
    }

    @Override
    public int compareTo(FormatVersion other) {
        return ORDER.compare(this, other);
    }

    @JsonValue
    @Override
    public String toString() {
        return major + "." + minor + "." + patch;
    }
}
