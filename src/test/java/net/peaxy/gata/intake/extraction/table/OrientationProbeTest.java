package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.table.PartProbe.Orientation;
import org.junit.jupiter.api.Test;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.ConvolveOp;
import java.awt.image.Kernel;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrientationProbeTest {

    private static final int ROWS = 30;
    private static final int[] COLUMN_X = {20, 300, 760, 900};

    /** A ruled parts list of 30 rows and 4 columns, like a MinerU table crop. */
    private static BufferedImage table() {
        BufferedImage img = new BufferedImage(1100, 40 + ROWS * 28, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        g.setColor(Color.BLACK);
        g.setStroke(new BasicStroke(2));
        g.drawRect(5, 5, img.getWidth() - 10, img.getHeight() - 10);
        for (int x : COLUMN_X) {
            g.drawLine(x - 10, 5, x - 10, img.getHeight() - 5);
        }
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 16));
        for (int r = 0; r < ROWS; r++) {
            int y = 40 + r * 28;
            g.drawLine(5, y + 8, img.getWidth() - 5, y + 8);
            g.drawString("5306-01-" + (100_000 + r * 37), COLUMN_X[0], y);
            g.drawString("BOLT, MACHINE, HEX HEAD " + (r % 7 + 1) + "/4-20 UNC", COLUMN_X[1], y);
            g.drawString(String.valueOf(r % 9 + 1), COLUMN_X[2], y);
            g.drawString("EA", COLUMN_X[3], y);
        }
        g.dispose();
        return img;
    }

    /** The image turned 90° clockwise, as a landscape table on a portrait page. */
    private static BufferedImage rotated(BufferedImage src) {
        BufferedImage out = new BufferedImage(src.getHeight(), src.getWidth(), BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < src.getHeight(); y++) {
            for (int x = 0; x < src.getWidth(); x++) {
                out.setRGB(src.getHeight() - 1 - y, x, src.getRGB(x, y));
            }
        }
        return out;
    }

    @Test
    void uprightTableHasHorizontalLines() {
        OrientationProbe.Result r = OrientationProbe.measure(table());

        assertEquals(Orientation.HORIZONTAL, r.orientation(), r.toString());
        assertTrue(r.horizontalPairs() > 5 * r.verticalPairs(), "clear majority: " + r);
    }

    @Test
    void tableTurned90DegreesHasVerticalLines() {
        OrientationProbe.Result r = OrientationProbe.measure(rotated(table()));

        assertEquals(Orientation.VERTICAL, r.orientation(), r.toString());
        assertTrue(r.verticalPairs() > 5 * r.horizontalPairs(), "clear majority: " + r);
    }

    /**
     * A poor scan: 45% resolution (about 7-pixel text), blurred so characters run together into
     * words, with salt-and-pepper speckle. Merged words must vote by their own direction.
     */
    private static BufferedImage poorScan(BufferedImage src) {
        int w = (int) (src.getWidth() * 0.45);
        int h = (int) (src.getHeight() * 0.45);
        BufferedImage small = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = small.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        float[] box = new float[9];
        Arrays.fill(box, 1 / 9f);
        BufferedImage blurred = new ConvolveOp(new Kernel(3, 3, box), ConvolveOp.EDGE_NO_OP, null).filter(small, null);
        Random random = new Random(1);
        for (int i = 0; i < w * h / 60; i++) {
            blurred.setRGB(random.nextInt(w), random.nextInt(h), random.nextBoolean() ? 0 : 0xFFFFFF);
        }
        return blurred;
    }

    @Test
    void poorScanStillShowsItsDirection() {
        BufferedImage scan = poorScan(table());

        assertEquals(Orientation.HORIZONTAL, OrientationProbe.measure(scan).orientation());
        assertEquals(Orientation.VERTICAL, OrientationProbe.measure(rotated(scan)).orientation());
    }

    @Test
    void blankImageIsUnknown() {
        BufferedImage blank = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = blank.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 400, 300);
        g.dispose();

        assertEquals(Orientation.UNKNOWN, OrientationProbe.measure(blank).orientation());
    }

    @Test
    void tooFewGlyphsIsUnknown() {
        BufferedImage img = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 400, 300);
        g.setColor(Color.BLACK);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 16));
        g.drawString("A1", 50, 50);
        g.dispose();

        assertEquals(Orientation.UNKNOWN, OrientationProbe.measure(img).orientation());
    }
}
