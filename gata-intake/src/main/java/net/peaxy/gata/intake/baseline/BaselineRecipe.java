package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.intake.baseline.BaselineRun.Profile;

import java.util.Map;

/**
 * What a level's chunks are made with: the version of the rules and their settings. Stored with a
 * build and compared with the current one, so a change of either makes the build stale.
 *
 * <p>Settings hold strings and integers only, so a recipe read back from JSON equals the one written.
 */
public record BaselineRecipe(String builderVersion, Map<String, Object> settings) {

    public BaselineRecipe {
        settings = Map.copyOf(settings);
    }

    static BaselineRecipe simple(SimpleChunker.Settings s) {
        return new BaselineRecipe(SimpleChunker.VERSION,
                Map.of("targetTokens", s.targetTokens(), "overlapTokens", s.overlapTokens()));
    }

    /** A profile version never changes once stored, so naming it covers every rule in it. */
    static BaselineRecipe structure(Profile p) {
        return new BaselineRecipe(StructureBaseline.VERSION,
                Map.of("profileId", p.id().toString(), "profile", p.name(), "profileVersion", p.version()));
    }
}
