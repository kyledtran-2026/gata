package net.peaxy.gata.intake.extraction.textlayer;

import net.peaxy.gata.intake.mineru.content.BBox;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.text.PDFTextStripperByArea;

import java.awt.geom.Rectangle2D;
import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reads the source PDF's text layer inside MinerU's block boxes, with PDFBox's own word breaks.
 *
 * <p>MinerU decides where blocks are; this reads what the PDF draws inside each of them. All boxes
 * of a page are read in one pass ({@link PDFTextStripperByArea}, one region per block), because
 * PDFBox parses a page's content stream once per extraction whatever the number of regions.
 *
 * <p>Coordinates follow {@code PdfTextLayerProbe}: MinerU's boxes are on a 0..1000 scale of the page
 * as displayed (the crop box turned by /Rotate), and PDFBox places glyphs in the same displayed space
 * with the origin top left. A glyph belongs to a region when its baseline start point lies inside,
 * so the box is widened only a little: enough for MinerU's rounding and boxes that hug the ink, not
 * enough to reach the next block's first baseline (at least a line's ascent below this box).
 */
public final class TextLayerReader implements PageReader, Closeable {

    /** Widening across: MinerU's boxes can start a hair right of a line's first glyph. */
    static final float X_TOLERANCE = 0.005f;
    /** Widening up and down: a baseline sits inside its box; this covers rounding of the 0..1000 scale. */
    static final float Y_TOLERANCE = 0.003f;

    private final PDDocument document;

    private TextLayerReader(PDDocument document) {
        this.document = document;
    }

    public static TextLayerReader open(Path pdf) throws IOException {
        return new TextLayerReader(Loader.loadPDF(pdf.toFile()));
    }

    public int pageCount() {
        return document.getNumberOfPages();
    }

    /**
     * The text inside each box of one page, keyed as given (MinerU's element index). Lines are joined
     * with one space, as MinerU joins them, so a line-end hyphen reads "STA- TOR" in both and the
     * hyphen repair treats them alike. A page outside the document gives an empty map.
     */
    @Override
    public Map<Integer, String> read(int pageIdx, Map<Integer, BBox> boxes) throws IOException {
        if (pageIdx < 0 || pageIdx >= document.getNumberOfPages() || boxes.isEmpty()) {
            return Map.of();
        }
        PDPage page = document.getPage(pageIdx);
        PDRectangle crop = page.getCropBox();
        boolean turned = page.getRotation() % 180 != 0;
        float width = turned ? crop.getHeight() : crop.getWidth();
        float height = turned ? crop.getWidth() : crop.getHeight();

        PDFTextStripperByArea stripper = new PDFTextStripperByArea();
        // Within one block, reading order is top to bottom and left to right; the content stream's own
        // order can jump between lines of a justified paragraph.
        stripper.setSortByPosition(true);
        boxes.forEach((element, box) -> stripper.addRegion(Integer.toString(element), region(box, width, height)));
        stripper.extractRegions(page);

        Map<Integer, String> text = new LinkedHashMap<>();
        boxes.keySet().forEach(element -> text.put(element, joinLines(stripper.getTextForRegion(Integer.toString(element)))));
        return text;
    }

    /** A 0..1000 box as a region of the displayed page, widened by the tolerances and kept on the page. */
    static Rectangle2D region(BBox box, float width, float height) {
        float x0 = clamp(box.x0() / 1000f - X_TOLERANCE) * width;
        float x1 = clamp(box.x1() / 1000f + X_TOLERANCE) * width;
        float y0 = clamp(box.y0() / 1000f - Y_TOLERANCE) * height;
        float y1 = clamp(box.y1() / 1000f + Y_TOLERANCE) * height;
        return new Rectangle2D.Float(x0, y0, Math.max(x1 - x0, 0), Math.max(y1 - y0, 0));
    }

    /** Lines joined with one space; runs of spaces and tabs become one space. */
    static String joinLines(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("\\s*\\R\\s*", " ").replaceAll("[ \\t\\u00A0]+", " ").strip();
    }

    private static float clamp(float share) {
        return Math.clamp(share, 0f, 1f);
    }

    @Override
    public void close() throws IOException {
        document.close();
    }
}
