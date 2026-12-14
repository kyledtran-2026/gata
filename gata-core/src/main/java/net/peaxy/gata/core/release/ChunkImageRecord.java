package net.peaxy.gata.core.release;

import java.util.UUID;

/**
 * A line of {@code data/chunk-images.ndjson}: an image that comes with a chunk.
 *
 * @param position the image's place among the chunk's images, from 1: by {@link ImageVia#strength()},
 *                 then document order, as GATA-IN's search shows them
 */
public record ChunkImageRecord(UUID chunkId, UUID imageId, ImageVia via, int position) {

    public ChunkImageRecord {
        Require.nonNull(chunkId, "chunkId");
        Require.nonNull(imageId, "imageId");
        Require.nonNull(via, "via");
        Require.positive(position, "position");
    }
}
