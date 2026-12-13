package net.peaxy.gata.intake.enrichment.image;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Optional;

/** Pixel dimensions of an image. */
public record ImageSize(int width, int height) {

    /**
     * Reads the dimensions from the image header without decoding the pixels, so checking a large
     * photo costs microseconds instead of a full decode.
     *
     * @return empty when no ImageIO reader understands the format (the JDK reads PNG, JPEG, GIF,
     *         BMP, TIFF, and WBMP; not WebP) or the header is damaged
     */
    public static Optional<ImageSize> read(byte[] image) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(image))) {
            if (in == null) {
                return Optional.empty();
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return Optional.empty();
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                return Optional.of(new ImageSize(reader.getWidth(0), reader.getHeight(0)));
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            // Some readers throw runtime exceptions on corrupt headers. Either way the size is unknown.
            return Optional.empty();
        }
    }
}