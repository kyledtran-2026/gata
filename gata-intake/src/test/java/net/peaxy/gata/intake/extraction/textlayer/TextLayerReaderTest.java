package net.peaxy.gata.intake.extraction.textlayer;

import net.peaxy.gata.intake.mineru.content.BBox;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reading by MinerU box on a generated letter page laid out like the manual: two columns, a heading
 * and a two-line paragraph in the first, a heading in the second, and a page number at the bottom.
 * Boxes are on MinerU's 0..1000 scale with the origin top left.
 */
class TextLayerReaderTest {

    private static final float WIDTH = PDRectangle.LETTER.getWidth();   // 612
    private static final float HEIGHT = PDRectangle.LETTER.getHeight(); // 792

    @TempDir
    static Path dir;
    private static Path pdf;

    @BeforeAll
    static void writePdf() throws IOException {
        pdf = dir.resolve("two-columns.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (PDPageContentStream out = new PDPageContentStream(doc, page)) {
                // Baselines are given from the top, as MinerU's boxes are; PDF space counts from the bottom.
                line(out, font, 12, 72, 100, "Cold Weather");
                line(out, font, 10, 72, 130, "In cold weather, fast engine starting");
                line(out, font, 10, 72, 144, "helps relieve the loads.");
                line(out, font, 12, 330, 100, "Engine Block Heater");
                line(out, font, 10, 72, 740, "4-6");
            }
            doc.save(pdf.toFile());
        }
    }

    private static void line(PDPageContentStream out, PDType1Font font, float size, float x, float baselineFromTop,
                             String text) throws IOException {
        out.beginText();
        out.setFont(font, size);
        out.newLineAtOffset(x, HEIGHT - baselineFromTop);
        out.showText(text);
        out.endText();
    }

    /** A box around text at {@code x} points from the left, from the top of its first line to below its last baseline. */
    private static BBox box(float x0, float x1, float top, float bottom) {
        return new BBox(Math.round(x0 / WIDTH * 1000), Math.round(top / HEIGHT * 1000),
                Math.round(x1 / WIDTH * 1000), Math.round(bottom / HEIGHT * 1000));
    }

    @Test
    void eachBoxReadsOnlyItsOwnText() throws IOException {
        Map<Integer, BBox> boxes = new LinkedHashMap<>();
        boxes.put(10, box(70, 300, 90, 104));    // first column heading
        boxes.put(11, box(70, 300, 121, 148));   // the paragraph, two lines; the column ends before 330
        boxes.put(12, box(328, 540, 90, 104));   // second column heading, same height as the first
        boxes.put(13, box(70, 100, 732, 744));   // page number

        try (TextLayerReader reader = TextLayerReader.open(pdf)) {
            Map<Integer, String> text = reader.read(0, boxes);

            assertThat(text).containsEntry(10, "Cold Weather")
                    .containsEntry(11, "In cold weather, fast engine starting helps relieve the loads.")
                    .containsEntry(12, "Engine Block Heater")
                    .containsEntry(13, "4-6");
        }
    }

    @Test
    void aBoxWithNothingInItReadsEmpty() throws IOException {
        try (TextLayerReader reader = TextLayerReader.open(pdf)) {
            assertThat(reader.read(0, Map.of(20, box(70, 500, 400, 450)))).containsEntry(20, "");
        }
    }

    @Test
    void aPageOutsideTheDocumentReadsNothing() throws IOException {
        try (TextLayerReader reader = TextLayerReader.open(pdf)) {
            assertThat(reader.pageCount()).isEqualTo(1);
            assertThat(reader.read(1, Map.of(1, box(70, 250, 90, 104)))).isEmpty();
        }
    }

    @Test
    void regionsAreWidenedALittleAndStayOnThePage() {
        Rectangle2D r = TextLayerReader.region(new BBox(0, 500, 1000, 600), 1000, 1000);
        assertThat(r.getX()).isZero();
        assertThat(r.getMaxX()).isEqualTo(1000.0);
        assertThat(r.getY()).isCloseTo(497.0, org.assertj.core.data.Offset.offset(0.01));
        assertThat(r.getMaxY()).isCloseTo(603.0, org.assertj.core.data.Offset.offset(0.01));
    }

    @Test
    void linesAreJoinedWithOneSpace() {
        assertThat(TextLayerReader.joinLines("In cold weather,\r\n  fast engine\nstarting \t helps\n")).isEqualTo(
                "In cold weather, fast engine starting helps");
        assertThat(TextLayerReader.joinLines(null)).isEmpty();
    }
}
