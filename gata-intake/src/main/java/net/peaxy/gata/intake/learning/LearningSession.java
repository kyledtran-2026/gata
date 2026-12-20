package net.peaxy.gata.intake.learning;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.UUID;

/**
 * A row of gata_learning_sessions without its report, which stage 5's analysis writes and the
 * report endpoint reads on its own.
 *
 * @param error why the last analysis failed; null after a successful one
 */
public record LearningSession(UUID id, UUID projectId, LearningSessionKind kind, LearningStatus status,
                              ProposalMethod method, @Nullable String error, Instant created, Instant updated,
                              @Nullable Instant analyzedAt, @Nullable Instant closedAt) {

    /** Whether the session still owns the project's hold point. */
    public boolean open() {
        return status.open();
    }
}
