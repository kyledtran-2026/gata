package net.peaxy.gata.intake.ingestion.step;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import org.jspecify.annotations.Nullable;

import java.time.Instant;

/**
 * Whether a step that stores model results (images in step 300, tables in step 320) redoes a
 * result it already has. Read from the run's refresh columns, which {@code POST /runs/{id}/refresh}
 * sets.
 *
 * <p>Without a refresh ({@link #NONE}: no mode, as {@code refresh_mode} is NULL) a step keeps every
 * stored description: a retry or a retrigger should only pay for what is missing or failed. A
 * refresh is how a run catches up with a new model or prompt without a new run (a new run starts
 * with empty tables and describes everything anyway).
 *
 * <p>Every mode is safe to repeat. STALE compares the stored model and prompt version with the
 * current ones, so a description redone once matches and is kept on the next attempt. ALL redoes
 * only descriptions written before the refresh was requested, so an attempt that stops part way
 * and is retried does not start over. FAILED keeps every description: the steps redo failed and
 * missing results on every run anyway, so FAILED is the way to ask for only that, for instance
 * after a fix that should make failed descriptions succeed, without redoing those the fix also
 * changed the prompt version of.
 *
 * @param mode        null when the run was never refreshed
 * @param requestedAt when the refresh was requested; null exactly when {@code mode} is
 */
public record Refresh(@Nullable Mode mode, @Nullable Instant requestedAt) {

    /**
     * A refresh mode, as {@code gata_ingestion_runs.refresh_mode} stores it. No value for "not
     * refreshed": that is a NULL column, and a request has to name one of these.
     */
    @Catalogued(name = "refreshMode", description = "Which stored model results a refreshed run redoes.",
            columns = "gata_ingestion_runs.refresh_mode")
    public enum Mode implements CodedValue {

        STALE("Stale", "Redo descriptions whose model or prompt version differs from the current ones."),
        ALL("All", "Redo every description written before the refresh was requested."),
        FAILED("Failed only", "Keep every description; redo only failed and missing ones, as the steps always do.");

        private final String label;
        private final String description;

        Mode(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    /** A run never refreshed: every stored description is kept. */
    public static final Refresh NONE = new Refresh(null, null);

    public Refresh {
        if ((mode == null) != (requestedAt == null)) {
            throw new IllegalArgumentException("requestedAt goes with a mode and only with one; mode " + mode);
        }
    }

    /** Whether the run was refreshed at all. */
    public boolean requested() {
        return mode != null;
    }

    /**
     * Whether a stored description must be written again.
     *
     * @param storedModel   model that wrote it
     * @param storedPrompt  prompt version it was written with; null for rows written before prompt
     *                      versions were recorded, which STALE therefore redoes
     * @param describedAt   when it was written; null when unknown, which ALL therefore redoes
     */
    public boolean redo(@Nullable String storedModel, @Nullable String storedPrompt, @Nullable Instant describedAt,
                        String currentModel, String currentPrompt) {
        if (mode == null) {
            return false;
        }
        return switch (mode) {
            case FAILED -> false;
            case STALE -> !currentModel.equals(storedModel) || !currentPrompt.equals(storedPrompt);
            case ALL -> describedAt == null || describedAt.isBefore(requestedAt);
        };
    }
}
