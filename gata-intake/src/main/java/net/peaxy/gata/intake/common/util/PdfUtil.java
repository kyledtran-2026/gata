package net.peaxy.gata.intake.common.util;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * PDF page count and page rendering with PDFBox 3 (org.apache.pdfbox:pdfbox).
 *
 * <p>Takes a file rather than a stream, because PDFBox needs random access; write an upload or an
 * object-store download to a temp file first. Pages are rendered and handed over one at a time, so
 * only one page image is in memory.
 */
public final class PdfUtil {

    /** One rendered page as PNG bytes. {@code pageNumber} starts at 1. */
    public record PageImage(int pageNumber, int pageCount, byte[] png) {
    }

    private PdfUtil() {
    }

    public static int pageCount(Path pdf) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdf.toFile())) {
            return document.getNumberOfPages();
        }
    }

    /** Renders every page. See {@link #renderPages(Path, int, int, float, boolean, Consumer)}. */
    public static int renderPages(Path pdf, float dpi, boolean grayscale, Consumer<PageImage> pages) throws IOException {
        return renderPages(pdf, 1, Integer.MAX_VALUE, dpi, grayscale, pages);
    }

    /**
     * Renders up to {@code maxPages} pages starting at {@code firstPage} (1-based) and passes each to
     * {@code pages} before rendering the next. Pages past the end are skipped.
     *
     * @param dpi 150 gives about 1240 × 1754 pixels for an A4 page, enough for most vision models
     * @return the document's total page count
     */
    public static int renderPages(Path pdf, int firstPage, int maxPages, float dpi, boolean grayscale,
                                  Consumer<PageImage> pages) throws IOException {
        if (firstPage < 1 || maxPages < 1) {
            throw new IllegalArgumentException("firstPage and maxPages must be at least 1");
        }
        try (PDDocument document = Loader.loadPDF(pdf.toFile())) {
            PDFRenderer renderer = new PDFRenderer(document);
            int count = document.getNumberOfPages();
            int last = (int) Math.min(count, (long) firstPage - 1 + maxPages);
            for (int i = firstPage - 1; i < last; i++) {
                BufferedImage image = renderer.renderImageWithDPI(i, dpi, grayscale ? ImageType.GRAY : ImageType.RGB);
                ByteArrayOutputStream png = new ByteArrayOutputStream();
                ImageIO.write(image, "png", png);
                pages.accept(new PageImage(i + 1, count, png.toByteArray()));
            }
            return count;
        }
    }
}
