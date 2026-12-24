package net.peaxy.gata.intake.baseline;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A project's baselines: every active run with its levels, and how the last build went.
 *
 * @param building  whether a build of the project runs now, on any instance
 * @param spaceId   the ACTIVE embedding space, in which builds are made; null when there is none
 * @param lastBuild the build running or last run on this instance; null after a restart. What was
 *                  built is in {@code runs}, which comes from the database
 */
public record BaselineStatus(UUID projectId, boolean building, @Nullable Short spaceId, @Nullable Report lastBuild,
                             List<Run> runs) {

    /** @param note why no baseline can be built for the run now; null when one can */
    public record Run(UUID documentId, String document, UUID runId, @Nullable String note,
                      Map<BaselineLevel, Level> levels) {
    }

    /**
     * One level of a run. Everything but {@code built} and {@code stale} is null when it is not built.
     *
     * @param stale       built, but no longer what a build would make now; the next build replaces it
     * @param staleReason why
     */
    public record Level(boolean built, boolean stale, @Nullable String staleReason, @Nullable Instant builtAt,
                        @Nullable Integer chunks, @Nullable String builderVersion,
                        @Nullable Map<String, Object> settings, @Nullable Short spaceId) {

        static final Level MISSING = new Level(false, false, null, null, null, null, null, null);

        static Level of(BaselineBuild b, @Nullable String staleReason) {
            return new Level(true, staleReason != null, staleReason, b.builtAt(), b.chunks(),
                    b.recipe().builderVersion(), b.recipe().settings(), b.spaceId());
        }
    }

    /** A level of a run that could not be built; the others go on. */
    public record Problem(UUID documentId, String document, UUID runId, BaselineLevel level, String message) {
    }

    /**
     * How a build went, updated after every level of a run.
     *
     * @param toBuild    levels of runs the build took on
     * @param built      of those, stored so far
     * @param stopped    why the build ended early (the embedding server is down, a shutdown); what was
     *                   built stays, and the next build continues
     */
    public record Report(Instant startedAt, @Nullable Instant finishedAt, int toBuild, int built, long chunks,
                         long embedded, long reused, long inputTokens, List<Problem> problems,
                         @Nullable String stopped) {

        public Report {
            problems = List.copyOf(problems);
        }

        static Report started(int toBuild) {
            return new Report(Instant.now(), null, toBuild, 0, 0, 0, 0, 0, List.of(), null);
        }

        Report plus(BaselineBuild b) {
            return new Report(startedAt, finishedAt, toBuild, built + 1, chunks + b.chunks(), embedded + b.embedded(),
                    reused + b.reused(), inputTokens + b.inputTokens(), problems, stopped);
        }

        Report plus(Problem p) {
            List<Problem> all = new ArrayList<>(problems);
            all.add(p);
            return new Report(startedAt, finishedAt, toBuild, built, chunks, embedded, reused, inputTokens, all, stopped);
        }

        Report stoppedBy(String reason) {
            return new Report(startedAt, finishedAt, toBuild, built, chunks, embedded, reused, inputTokens, problems, reason);
        }

        Report finished() {
            return new Report(startedAt, Instant.now(), toBuild, built, chunks, embedded, reused, inputTokens, problems, stopped);
        }
    }
}
