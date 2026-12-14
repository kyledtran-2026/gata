package net.peaxy.gata.core.search;

import java.util.UUID;

/**
 * A chunk a retrieval found, with that retrieval's own score: a cosine distance for a vector list
 * (lower is closer), a keyword score for a keyword list (higher is better). Lists are ordered best
 * first; {@link Ranking} uses the order and keeps the score only where a mode returns one list alone.
 */
public record Ranked(UUID chunkId, double score) {
}
