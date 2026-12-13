package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;

import java.util.Set;

/**
 * The profile's chunking rules with the embedding model's limit applied.
 *
 * @param targetTokens       a chunk is closed once it reaches this many tokens, header included
 * @param maxTokens          no chunk's embedded text (header and text) exceeds this: the smaller of
 *                           the profile's maxTokens and the model's budget
 * @param minTokens          a leaf section with less content is joined with its next sibling
 * @param overlapTokens      tokens repeated between the parts of a split oversized unit
 * @param tableInlineMaxRows tables with at most this many rows stay in the text when they fit
 */
public record ChunkSettings(int targetTokens, int maxTokens, int minTokens, int overlapTokens,
                            Set<ExtractionProfile.Exclusion> exclude, int tableInlineMaxRows) {

    /** Smallest maxTokens that leaves room for a header and some text. */
    static final int MIN_MAX_TOKENS = 64;

    public ChunkSettings {
        exclude = Set.copyOf(exclude);
        if (maxTokens < MIN_MAX_TOKENS) {
            throw new IllegalArgumentException("maxTokens must be at least " + MIN_MAX_TOKENS + ", not " + maxTokens);
        }
    }

    /**
     * Applies the model's budget to the profile. The budget wins over the profile because text past
     * it would be rejected by the embedding server; the other values are kept consistent with it.
     *
     * @param budget tokens a chunk's embedded text may have (EmbeddingSpace.budget)
     */
    public static ChunkSettings of(ExtractionProfile.Chunking profile, int budget) {
        int max = Math.min(profile.maxTokens(), budget);
        int target = Math.min(profile.targetTokens(), max);
        int min = Math.min(profile.minTokens(), target);
        int overlap = Math.min(profile.overlapTokens(), target / 2);
        return new ChunkSettings(target, max, min, overlap, profile.exclude(), profile.tableInlineMaxRows());
    }

    public boolean excludes(ExtractionProfile.Exclusion e) {
        return exclude.contains(e);
    }
}
