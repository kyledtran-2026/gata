package net.peaxy.gata.intake.learning;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.UUID;

/**
 * A sample of a session with where its parsing stands, derived from its run when read.
 *
 * @param runId          run whose parsing output is used; null once that run is deleted
 * @param role           set by analysis; null before it and for excluded samples
 * @param groupNo        set by analysis; null before it and for excluded samples
 * @param excludedReason why the sample is left out; null when it is used
 */
public record LearningSample(UUID documentId, String filename, @Nullable UUID runId, SampleState state,
                             @Nullable SampleRole role, @Nullable Integer groupNo,
                             @Nullable SampleExclusion excludedReason, Instant added) {
}
