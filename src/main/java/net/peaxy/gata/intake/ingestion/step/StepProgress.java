package net.peaxy.gata.intake.ingestion.step;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * Item progress of a running step attempt, for steps that process many items one model call at a
 * time (25 image descriptions, 27 table descriptions). Read it from the gata_step_progress view.
 *
 * <p>An interface, with {@link JdbcStepProgress} as the application's implementation, so a step
 * handler's tests pass {@link #NONE} instead of a database.
 */
public interface StepProgress {

    /** Records nothing; for tests and for callers outside a step attempt. */
    StepProgress NONE = (runId, step, total) -> Tracker.NONE;

    /**
     * Records how many items the attempt has to process and resets the counts, so a step that
     * calls this again in the same attempt starts from zero.
     */
    Tracker start(UUID runId, int step, int total);

    /** Progress of one attempt. Safe to use from many threads at once. */
    interface Tracker {

        Tracker NONE = new Tracker() {
            @Override
            public void done(@Nullable String item) {
            }

            @Override
            public void failed(@Nullable String item) {
            }
        };

        /** One item finished; {@code item} names it for the progress view, for example "Table 7-83". */
        void done(@Nullable String item);

        /** One item finished and failed. */
        void failed(@Nullable String item);
    }
}
