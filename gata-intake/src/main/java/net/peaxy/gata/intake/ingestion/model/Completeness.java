package net.peaxy.gata.intake.ingestion.model;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.Collection;

/**
 * How complete a completed run is. A run reaches step 1000 when every required step finished;
 * optional steps may have left gaps (PARTIAL or SKIPPED results), which a refresh in FAILED mode
 * fills later. The run is searchable either way.
 */
public enum Completeness {

    /** Every step's result is DONE. */
    COMPLETE,
    /** At least one step is PARTIAL or SKIPPED. */
    COMPLETE_WITH_GAPS;

    /** Null while the run has not completed: until then, gaps may still be filled by later attempts. */
    public static @Nullable Completeness of(@Nullable Instant completedAt, Collection<RunStepResult> results) {
        if (completedAt == null) {
            return null;
        }
        return results.stream().anyMatch(r -> r.status().isGap()) ? COMPLETE_WITH_GAPS : COMPLETE;
    }
}
