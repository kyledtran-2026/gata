package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.table.PartProbe.TextLayer;
import net.peaxy.gata.intake.mineru.content.BBox;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Tells what text the source PDF holds inside a table's box: text the PDF draws, invisible text an
 * OCR tool laid over a scan, or none.
 *
 * <p>This decides how a page without MinerU rows is read. Drawn text gives exact rows by position
 * with no model call. An OCR layer exists but its quality is unknown. No text leaves the vision model.
 *
 * <p>MinerU's boxes are on a 0..1000 scale of the page as displayed, which is the crop box turned by
 * the page's /Rotate. PDFBox reports glyph positions in the same displayed space (origin top left),
 * so the box is scaled to the displayed width and height. Each page's glyphs are collected once and
 * reused for every box on it.
 */
public final class PdfTextLayerProbe implements Closeable {

    /** Fewer characters than this in a box is not a text layer (a page number, a stray label). */
    static final int MIN_CHARACTERS = 10;
    /** The box is widened by this share of the page, because MinerU's boxes hug the ink. */
    static final float TOLERANCE = 0.01f;

    /**
     * @param visible   characters drawn visibly inside the box
     * @param invisible characters drawn with rendering mode 3 (neither fill nor stroke), the mark of an OCR layer
     */
    public record Result(TextLayer layer, int visible, int invisible) {

        static final Result UNKNOWN = new Result(TextLayer.UNKNOWN, 0, 0);

        public int characters() {
            return visible + invisible;
        }
    }

    private record Glyph(float x, float y, boolean invisible) {
    }

    private final PDDocument document;
    private final Map<Integer, List<Glyph>> glyphsByPage = new HashMap<>();

    private PdfTextLayerProbe(PDDocument document) {
        this.document = document;
    }

    public static PdfTextLayerProbe open(Path pdf) throws IOException {
        return new PdfTextLayerProbe(Loader.loadPDF(pdf.toFile()));
    }

    public Result measure(int pageIdx, BBox box) throws IOException {
        if (pageIdx < 0 || pageIdx >= document.getNumberOfPages()) {
            return Result.UNKNOWN;
        }
        PDPage page = document.getPage(pageIdx);
        PDRectangle crop = page.getCropBox();
        boolean turned = page.getRotation() % 180 != 0;
        float width = turned ? crop.getHeight() : crop.getWidth();
        float height = turned ? crop.getWidth() : crop.getHeight();
        float x0 = (box.x0() / 1000f - TOLERANCE) * width;
        float x1 = (box.x1() / 1000f + TOLERANCE) * width;
        float y0 = (box.y0() / 1000f - TOLERANCE) * height;
        float y1 = (box.y1() / 1000f + TOLERANCE) * height;

        int visible = 0;
        int invisible = 0;
        for (Glyph g : glyphs(pageIdx)) {
            if (g.x() >= x0 && g.x() <= x1 && g.y() >= y0 && g.y() <= y1) {
                if (g.invisible()) {
                    invisible++;
                } else {
                    visible++;
                }
            }
        }
        TextLayer layer;
        if (visible + invisible < MIN_CHARACTERS) {
            layer = TextLayer.NONE;
        } else {
            layer = invisible > visible ? TextLayer.OCR : TextLayer.NATIVE;
        }
        return new Result(layer, visible, invisible);
    }

    private List<Glyph> glyphs(int pageIdx) throws IOException {
        List<Glyph> cached = glyphsByPage.get(pageIdx);
        if (cached != null) {
            return cached;
        }
        GlyphCollector collector = new GlyphCollector();
        collector.setStartPage(pageIdx + 1);
        collector.setEndPage(pageIdx + 1);
        collector.getText(document); // the text is discarded; processTextPosition collects the glyphs
        glyphsByPage.put(pageIdx, collector.glyphs);
        return collector.glyphs;
    }

    @Override
    public void close() throws IOException {
        document.close();
    }

    /**
     * Records each glyph's displayed position and whether it is invisible. The rendering mode is read
     * from the graphics state while the glyph is being shown, which is the only time it is known.
     */
    private static final class GlyphCollector extends PDFTextStripper {

        final List<Glyph> glyphs = new ArrayList<>();

        GlyphCollector() throws IOException {
            super();
        }

        @Override
        protected void processTextPosition(TextPosition text) {
            String unicode = text.getUnicode();
            if (unicode == null || unicode.isBlank()) {
                return;
            }
            boolean invisible = getGraphicsState().getTextState().getRenderingMode() == RenderingMode.NEITHER;
            // getY() is the baseline; half the glyph height up is its middle, which sits inside a tight box.
            glyphs.add(new Glyph(text.getX(), text.getY() - text.getHeight() / 2, invisible));
        }
    }
}
