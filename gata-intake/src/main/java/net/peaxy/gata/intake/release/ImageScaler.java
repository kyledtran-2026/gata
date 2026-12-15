package net.peaxy.gata.intake.release;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;

/**
 * Scales an image down so its longer edge is at most the release's max edge. Smaller images, and
 * formats ImageIO cannot read, are kept as they are: a picture in its own bytes is better than none.
 */
final class ImageScaler {

    /** The image as released, with its file extension and size in pixels. */
    record Scaled(byte[] bytes, String extension, int width, int height) {
    }

    private ImageScaler() {
    }

    static Scaled scale(byte[] original, String extension, int maxEdge, double jpegQuality, int width, int height)
            throws IOException {
        String ext = normalize(extension);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(original));
        if (image == null) {
            return new Scaled(original, ext, Math.max(width, 1), Math.max(height, 1));
        }
        int w = image.getWidth();
        int h = image.getHeight();
        if (Math.max(w, h) <= maxEdge) {
            return new Scaled(original, ext, w, h);
        }
        double f = (double) maxEdge / Math.max(w, h);
        int nw = Math.max(1, (int) Math.round(w * f));
        int nh = Math.max(1, (int) Math.round(h * f));
        boolean jpeg = ext.equals("jpg");
        // JPEG has no alpha channel; PNG keeps it.
        BufferedImage out = new BufferedImage(nw, nh, jpeg ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(image, 0, 0, nw, nh, null);
        } finally {
            g.dispose();
        }
        return new Scaled(jpeg ? jpeg(out, jpegQuality) : png(out), jpeg ? "jpg" : "png", nw, nh);
    }

    private static byte[] jpeg(BufferedImage image, double quality) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality((float) quality);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    private static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }

    static String normalize(String extension) {
        String ext = extension.toLowerCase(Locale.ROOT);
        return ext.equals("jpeg") ? "jpg" : ext;
    }
}
