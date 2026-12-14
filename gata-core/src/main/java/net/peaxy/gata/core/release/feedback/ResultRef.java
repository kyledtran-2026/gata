package net.peaxy.gata.core.release.feedback;

import net.peaxy.gata.core.release.ChunkKey;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A chunk shown with an answer. Carries the chunk's id in its release and its stable key, so
 * GATA-IN finds the passage even after the document is processed again.
 *
 * @param rank     position among the results shown, from 1
 * @param score    the fused score that ranked it
 * @param lists    the retrieval lists that found it
 * @param cited    whether the answer cites it
 * @param relevant the user's judgment of the passage: true, false, or null when not judged
 */
public record ResultRef(UUID chunkId, UUID documentId, int documentVersion, int ordinal, String embedSha256,
                        int rank, double score, Set<RetrievalList> lists, boolean cited, @Nullable Boolean relevant) {

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    public ResultRef {
        Objects.requireNonNull(chunkId, "chunkId is required");
        Objects.requireNonNull(documentId, "documentId is required");
        if (documentVersion < 1 || ordinal < 1 || rank < 1) {
            throw new IllegalArgumentException("documentVersion, ordinal and rank start at 1");
        }
        if (embedSha256 == null || !SHA256.matcher(embedSha256).matches()) {
            throw new IllegalArgumentException("embedSha256 must be 64 lowercase hex characters");
        }
        if (!Double.isFinite(score)) {
            throw new IllegalArgumentException("score must be finite");
        }
        if (lists == null || lists.isEmpty()) {
            throw new IllegalArgumentException("A result was found by at least one list");
        }
        // Enum order, so the record writes the same JSON however the set was built.
        lists = Collections.unmodifiableSet(EnumSet.copyOf(lists));
    }

    public ChunkKey key() {
        return new ChunkKey(documentId, documentVersion, ordinal);
    }
}
