package net.peaxy.gata.intake.search;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * An image that comes with a search hit, from the view gata_chunk_images. The object key stays
 * on the server: clients fetch the file through {@code href}, so the bucket layout can change
 * without breaking them.
 *
 * @param via          how the chunk links to the image; a client shows DESCRIBES and CONTAINS
 *                     images with the passage, and REFERENCES ones as related
 * @param elementIndex MinerU element of the image, for document order
 * @param pageIdx      page of the image, 0-based; null for an uploaded image
 * @param title        short label from the vision model; null when the image was not described
 * @param kind         image category from the vision model; null when not described
 * @param href         where the file is served: {@code /api/v1/images/{imageId}}
 */
public record ChunkImage(UUID imageId, Via via, int elementIndex, @Nullable Integer pageIdx, @Nullable String caption,
                         @Nullable String title, @Nullable String kind, @Nullable Integer width,
                         @Nullable Integer height, String href) {

    /** Strongest first, as gata_chunk_images.via_rank orders them. */
    public enum Via {
        /** A FIGURE chunk: its text is this image's description. */
        DESCRIBES,
        /** The image's element is in the chunk: its caption is in the text, or it is a table read from an image. */
        CONTAINS,
        /** The drawing a drawing table's chunk belongs to. */
        DRAWING,
        /** The chunk's text names the figure ("see Figure 3-5"). */
        REFERENCES
    }

    static String href(UUID imageId) {
        return "/api/v1/images/" + imageId;
    }
}
