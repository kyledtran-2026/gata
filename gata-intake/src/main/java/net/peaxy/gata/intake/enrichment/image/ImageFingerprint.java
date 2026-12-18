package net.peaxy.gata.intake.enrichment.image;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Optional;

/**
 * What a small image looks like, coarsely enough that two crops of the same printed icon match:
 * a 256-bit difference hash and the aspect ratio.
 *
 * <p>MinerU writes every image it crops to its own file, so the WARNING sign printed on 120 pages
 * is 120 files whose bytes differ (each crop has its own edges and JPEG noise) and the file name,
 * which MinerU derives from the crop, does not repeat either. Step 300 would describe each one. Two
 * crops of the same icon look alike at low resolution, though: the image is scaled to 17x16 gray
 * pixels and each bit says whether a pixel is clearly brighter than its right neighbour (by more
 * than {@value #MIN_STEP} gray levels). Comparing neighbours ignores brightness and contrast, and
 * the margin keeps JPEG noise in flat areas, where neighbours are equal, from flipping bits.
 *
 * <p>The hash only compares small images. On a large drawing, 256 bits cannot tell two sheets of
 * the same flowchart apart, and copying the wrong description is worse than a model call, so step
 * 25 compares only images below a share of the page.
 *
 * @param bits   the hash, row by row; bit i of word i / 64
 * @param aspect width divided by height
 */
public record ImageFingerprint(long[] bits, double aspect) {

    static final int WIDTH = 17;
    static final int HEIGHT = 16;
    /** Gray levels a pixel must exceed its right neighbour by to set its bit. */
    static final int MIN_STEP = 12;
    /** Fingerprints this many bits apart or fewer are the same image (3% of 256). */
    static final int MAX_DISTANCE = 8;
    /** Aspect ratios within this factor of each other count as the same shape. */
    static final double MAX_ASPECT_RATIO = 1.1;

    /** The fingerprint of an image, or empty when Java cannot decode it (WebP, some CMYK JPEGs). */
    public static Optional<ImageFingerprint> of(byte[] image) {
        BufferedImage source;
        try {
            source = ImageIO.read(new ByteArrayInputStream(image));
        } catch (IOException | RuntimeException e) {
            return Optional.empty(); // an image Java cannot read is described on its own
        }
        if (source == null || source.getWidth() < 2 || source.getHeight() < 2) {
            return Optional.empty();
        }
        BufferedImage small = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = small.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(source, 0, 0, WIDTH, HEIGHT, null);
        } finally {
            g.dispose();
        }
        long[] bits = new long[(WIDTH - 1) * HEIGHT / 64];
        int bit = 0;
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH - 1; x++, bit++) {
                int left = small.getRaster().getSample(x, y, 0);
                int right = small.getRaster().getSample(x + 1, y, 0);
                if (left > right + MIN_STEP) {
                    bits[bit / 64] |= 1L << (bit % 64);
                }
            }
        }
        return Optional.of(new ImageFingerprint(bits, (double) source.getWidth() / source.getHeight()));
    }

    /** Whether the two are the same image: the same shape and at most {@value #MAX_DISTANCE} bits apart. */
    public boolean sameAs(ImageFingerprint other) {
        double ratio = Math.max(aspect, other.aspect) / Math.min(aspect, other.aspect);
        return ratio <= MAX_ASPECT_RATIO && distance(other) <= MAX_DISTANCE;
    }

    int distance(ImageFingerprint other) {
        int d = 0;
        for (int i = 0; i < bits.length; i++) {
            d += Long.bitCount(bits[i] ^ other.bits[i]);
        }
        return d;
    }
}
