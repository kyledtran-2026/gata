package net.peaxy.gata.intake.ingestion.step;

import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * What a step that works through items (images, table pages, tables, chunks, vectors) produced
 * for the run: the four numbers of gata_run_step_results, from which the database computes the
 * step's coverage.
 *
 * <p>The counts are the run's, not the attempt's: an item kept from an earlier attempt or reused
 * from an earlier run counts as ok, so a retried step reports what the run has, not what the last
 * attempt happened to do.
 *
 * @param total      items the step considered
 * @param ok         items with a usable result
 * @param failed     items the step tried and could not do; they make the step PARTIAL
 * @param skipped    items left out on purpose (too small, too short, a kind not selected); not a gap
 * @param firstError an example of why items failed, for the step result's error; null when none failed
 */
public record ItemCounts(long total, long ok, long failed, long skipped, @Nullable String firstError) {

    public ItemCounts {
        if (total < 0 || ok < 0 || failed < 0 || skipped < 0) {
            throw new IllegalArgumentException("Item counts cannot be negative: " + total + ", " + ok + ", "
                    + failed + ", " + skipped);
        }
        if (ok + failed + skipped > total) {
            throw new IllegalArgumentException("ok + failed + skipped (%d + %d + %d) exceeds total %d"
                    .formatted(ok, failed, skipped, total));
        }
        if (failed == 0) {
            firstError = null;
        }
    }

    /** Counts without an example error. */
    public static ItemCounts of(long total, long ok, long failed, long skipped) {
        return new ItemCounts(total, ok, failed, skipped, null);
    }

    /** A count from a summary row, which JdbcClient returns as a Long; 0 when the column is missing or null. */
    public static long count(Map<String, ?> row, String column) {
        return row.get(column) instanceof Number n ? n.longValue() : 0;
    }

    /** Every item usable: a step whose items cannot fail one by one (embedding). */
    public static ItemCounts allOk(long total) {
        return of(total, total, 0, 0);
    }

    /** These counts with {@code error} as the example of why items failed. */
    public ItemCounts withFirstError(@Nullable String error) {
        return new ItemCounts(total, ok, failed, skipped, error);
    }

    /**
     * The error a PARTIAL step result carries: the example when there is one, else how many items
     * failed, so a PARTIAL result never lacks one.
     */
    public String partialError() {
        return firstError != null && !firstError.isBlank()
                ? firstError
                : failed + " of " + total + " items failed";
    }

    /** Share of the items meant to be processed that are usable, as the database computes it; 1 with none meant. */
    public double coverage() {
        long meant = total - skipped;
        return meant == 0 ? 1.0 : (double) ok / meant;
    }
}
