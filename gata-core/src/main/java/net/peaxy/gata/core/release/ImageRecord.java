package net.peaxy.gata.core.release;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * A line of {@code data/images.ndjson}: an image a released chunk links to.
 *
 * @param file   {@code files/images/<sha256>.<ext>}; several images may share one file
 * @param sha256 SHA-256 of the file's bytes
 * @param kind   what step 300 judged the image to be (DIAGRAM, PHOTO, ...); a string, because the
 *               set grows with the vision prompt and a reader only displays it
 * @param width  pixels of the file as released
 */
public record ImageRecord(UUID id, UUID documentId, int pageIdx, String file, String sha256,
                          @Nullable String caption, @Nullable String title, @Nullable String kind,
                          @Nullable String description, int width, int height) {

    public ImageRecord {
        Require.nonNull(id, "id");
        Require.nonNull(documentId, "documentId");
        Require.nonNegative(pageIdx, "pageIdx");
        PackagePaths.requireSafe(file);
        if (!file.startsWith(PackagePaths.IMAGE_FILES)) {
            throw new IllegalArgumentException("An image file must be under " + PackagePaths.IMAGE_FILES + ": " + file);
        }
        Require.sha256(sha256, "sha256");
        Require.positive(width, "width");
        Require.positive(height, "height");
    }
}
