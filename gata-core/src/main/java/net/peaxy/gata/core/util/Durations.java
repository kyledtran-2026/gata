package net.peaxy.gata.core.util;

import java.time.Duration;
import java.util.Locale;

/**
 * Elapsed times for messages people read: "850 ms", "48.3 s", "3 min 05 s", "1 h 02 min".
 * One decimal under a minute, because the difference between 59.9 s and 60.0 s is what shows a
 * proxy timeout; whole seconds above it, where that precision is noise.
 */
public final class Durations {

    private Durations() {
    }

    public static String human(Duration d) {
        long ms = Math.max(0, d.toMillis());
        if (ms < 1_000) {
            return ms + " ms";
        }
        if (ms < 60_000) {
            return String.format(Locale.ROOT, "%.1f s", ms / 1000.0);
        }
        long s = ms / 1000;
        if (s < 3_600) {
            return String.format(Locale.ROOT, "%d min %02d s", s / 60, s % 60);
        }
        return String.format(Locale.ROOT, "%d h %02d min", s / 3600, (s % 3600) / 60);
    }

    /** Time since a {@link System#nanoTime()} reading. */
    public static Duration since(long startNanos) {
        return Duration.ofNanos(System.nanoTime() - startNanos);
    }
}
