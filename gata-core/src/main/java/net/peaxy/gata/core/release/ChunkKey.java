package net.peaxy.gata.core.release;

import java.util.UUID;

/**
 * The stable key of a chunk. Chunk ids change whenever a document is processed again; the same
 * document version always yields the same ordinals, so feedback recorded against one release
 * still names the same passage in GATA-IN, which keeps released runs while their release is live.
 */
public record ChunkKey(UUID documentId, int documentVersion, int ordinal) {

    public ChunkKey {
        Require.nonNull(documentId, "documentId");
        Require.positive(documentVersion, "documentVersion");
        Require.positive(ordinal, "ordinal");
    }
}
