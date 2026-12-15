package net.peaxy.gata.intake.release;

import org.jspecify.annotations.Nullable;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A satisfiable byte range of a file (RFC 9110): first and last byte, inclusive. */
record ByteRange(long first, long last) {

    private static final Pattern RANGE = Pattern.compile("bytes=(\\d*)-(\\d*)");

    long length() {
        return last - first + 1;
    }

    /**
     * Parses a Range header against the file size. Null when there is none or it is not a single
     * bytes range: the file is then served whole, which RFC 9110 allows.
     *
     * @throws IllegalArgumentException when the range lies outside the file (416)
     */
    static @Nullable ByteRange parse(@Nullable String header, long size) {
        if (header == null) {
            return null;
        }
        Matcher m = RANGE.matcher(header.strip());
        if (!m.matches() || (m.group(1).isEmpty() && m.group(2).isEmpty())) {
            return null;
        }
        long first;
        long last;
        if (m.group(1).isEmpty()) {
            long suffix = Long.parseLong(m.group(2));  // bytes=-500: the last 500 bytes
            first = Math.max(0, size - suffix);
            last = size - 1;
        } else {
            first = Long.parseLong(m.group(1));
            last = m.group(2).isEmpty() ? size - 1 : Math.min(Long.parseLong(m.group(2)), size - 1);
        }
        if (first >= size || last < first) {
            throw new IllegalArgumentException("Range " + header + " is outside the file's " + size + " bytes");
        }
        return new ByteRange(first, last);
    }
}
