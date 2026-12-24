package net.peaxy.gata.intake.baseline;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.UUID;

/** A row of gata_baseline_builds: the last build of one level of a run. */
public record BaselineBuild(UUID runId, BaselineLevel level, short spaceId, BaselineRecipe recipe, int chunks,
                            int embedded, int reused, long inputTokens, Instant builtAt) {

    /**
     * Why the build no longer stands for the run; null when it is current.
     *
     * @param activeSpace the ACTIVE embedding space, the one searches use; null when there is none
     * @param current     what a build made now would use; null when that is only known by building
     * @param completedAt when the run last finished. A refresh keeps the run's id but can change its
     *                    text (step 205) or its profile, so a build older than the run's last finish
     *                    is stale. Rebuilding unchanged text calls no model: its vectors are copied.
     */
    public @Nullable String staleReason(@Nullable Short activeSpace, @Nullable BaselineRecipe current,
                                        @Nullable Instant completedAt) {
        if (activeSpace == null) {
            return "No embedding space is ACTIVE";
        }
        if (spaceId != activeSpace) {
            return "Built in embedding space " + spaceId + "; the ACTIVE one is " + activeSpace;
        }
        if (current != null && !recipe.builderVersion().equals(current.builderVersion())) {
            return "Built with version " + recipe.builderVersion() + " of the rules; the current one is "
                    + current.builderVersion();
        }
        if (current != null && !recipe.settings().equals(current.settings())) {
            return "Built with settings " + recipe.settings() + "; the current ones are " + current.settings();
        }
        if (completedAt == null || completedAt.isAfter(builtAt)) {
            return "The run was refreshed after the build";
        }
        return null;
    }
}
