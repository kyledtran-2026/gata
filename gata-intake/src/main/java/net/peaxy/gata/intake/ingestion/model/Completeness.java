package net.peaxy.gata.intake.ingestion.model;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.Collection;

/**
 * How complete a completed run is. A run reaches step 1000 when every required step finished;
 * optional steps may have left gaps (PARTIAL or SKIPPED results), which a refresh in FAILED mode
 * fills later. The run is searchable either way. Not stored: derived from the step results.
 */
@Catalogued(name = "completeness", description = "Whether a completed run has gaps a refresh can fill.")
public enum Completeness implements CodedValue {

    COMPLETE("Complete", "Every step's result is DONE."),
    COMPLETE_WITH_GAPS("Complete with gaps", "At least one step is PARTIAL or SKIPPED.");

    private final String label;
    private final String description;

    Completeness(String label, String description) {
        this.label = label;
        this.description = description;
    }

    /** Null while the run has not completed: until then, gaps may still be filled by later attempts. */
    public static @Nullable Completeness of(@Nullable Instant completedAt, Collection<RunStepResult> results) {
        if (completedAt == null) {
            return null;
        }
        return results.stream().anyMatch(r -> r.status().isGap()) ? COMPLETE_WITH_GAPS : COMPLETE;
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
