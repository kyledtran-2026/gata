package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.table.PartProbe.Orientation;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds the direction of the text lines in a table image without a model.
 *
 * <p>The image is binarized and its ruling lines removed, which leaves glyphs as connected blobs.
 * Each blob votes for the line direction:
 *
 * <ul>
 * <li>A blob much longer than a typical glyph is several characters run together (blurred or
 *     low-resolution scans merge words); it lies along its line and votes for its own direction.</li>
 * <li>Any other blob votes for the side its nearest neighbour is on, measured edge to edge between
 *     blobs that overlap on the other axis. Inside a line characters are closer together than to
 *     the lines above and below.</li>
 * </ul>
 *
 * <p>Ink profiles are not used: in a parts list every row has the same format, so characters line
 * up in columns and a column profile shows as many bands as a row profile. Centre distances are not
 * used either: the centre of a merged word is further from the next word than from the line above.
 *
 * <p>This is a triage signal for counting how many pages need turning. It cannot tell upright from
 * upside down; that takes text recognition.
 */
public final class OrientationProbe {

    /** Images are scaled down to this longest side, which keeps small print as separate glyphs. */
    static final int MAX_SIDE = 1600;
    /** One direction needs this many times the votes of the other. */
    static final double MIN_RATIO = 1.8;
    /** Fewer votes than this is too little text to judge. */
    static final int MIN_VOTES = 20;
    /** A dark run longer than this share of the image side is a ruling line, not text. */
    static final double RULE_FRACTION = 0.12;
    /** Blobs with fewer pixels are specks; blobs larger than this share of the side are not glyphs. */
    static final int MIN_BLOB_PIXELS = 4;
    static final double MAX_BLOB_FRACTION = 0.1;
    /** Neighbours with a gap wider than this are not in the same text; such blobs do not vote. */
    static final int MAX_NEIGHBOUR_GAP = 60;
    /** Blobs must overlap by this share of the smaller one on the other axis to be neighbours in a line. */
    static final double MIN_OVERLAP = 0.5;
    /** A blob this many times longer than wide, and longer than {@link #MERGED_LENGTH} typical glyph thicknesses, is merged text. */
    static final double MERGED_ASPECT = 3.0;
    static final double MERGED_LENGTH = 2.5;

    /**
     * @param horizontalPairs blobs voting for lines that run across the image
     * @param verticalPairs   blobs voting for lines that run down the image
     */
    public record Result(Orientation orientation, int horizontalPairs, int verticalPairs) {
    }

    private OrientationProbe() {
    }

    public static Result measure(BufferedImage image) {
        BufferedImage gray = grayscale(image);
        int w = gray.getWidth();
        int h = gray.getHeight();
        if (w < 8 || h < 8) {
            return new Result(Orientation.UNKNOWN, 0, 0);
        }
        int[] pixels = gray.getRaster().getPixels(0, 0, w, h, (int[]) null);
        int threshold = otsu(pixels);
        boolean[] dark = new boolean[w * h];
        int ink = 0;
        for (int i = 0; i < pixels.length; i++) {
            dark[i] = pixels[i] < threshold;
            ink += dark[i] ? 1 : 0;
        }
        double inkShare = (double) ink / pixels.length;
        if (inkShare < 0.002 || inkShare > 0.6) {
            return new Result(Orientation.UNKNOWN, 0, 0); // blank, or a solid image
        }
        removeRules(dark, w, h);

        int horizontal = 0;
        int vertical = 0;
        for (Boolean sideways : votes(glyphBoxes(dark, w, h))) {
            if (sideways) {
                horizontal++;
            } else {
                vertical++;
            }
        }
        Orientation o;
        if (horizontal + vertical < MIN_VOTES) {
            o = Orientation.UNKNOWN;
        } else if (horizontal >= MIN_RATIO * Math.max(1, vertical)) {
            o = Orientation.HORIZONTAL;
        } else if (vertical >= MIN_RATIO * Math.max(1, horizontal)) {
            o = Orientation.VERTICAL;
        } else {
            o = Orientation.UNKNOWN;
        }
        return new Result(o, horizontal, vertical);
    }

    /** Grayscale copy, scaled down so the longest side is at most {@link #MAX_SIDE}. */
    private static BufferedImage grayscale(BufferedImage src) {
        double scale = Math.min(1.0, (double) MAX_SIDE / Math.max(src.getWidth(), src.getHeight()));
        int w = Math.max(1, (int) Math.round(src.getWidth() * scale));
        int h = Math.max(1, (int) Math.round(src.getHeight() * scale));
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    /** Otsu's threshold: the gray level that best separates ink from paper. */
    static int otsu(int[] pixels) {
        int[] histogram = new int[256];
        for (int p : pixels) {
            histogram[p & 0xFF]++;
        }
        long total = pixels.length;
        double sumAll = 0;
        for (int i = 0; i < 256; i++) {
            sumAll += (double) i * histogram[i];
        }
        double sumBelow = 0;
        long below = 0;
        double best = -1;
        int threshold = 128;
        for (int t = 0; t < 256; t++) {
            below += histogram[t];
            if (below == 0) {
                continue;
            }
            long above = total - below;
            if (above == 0) {
                break;
            }
            sumBelow += (double) t * histogram[t];
            double meanBelow = sumBelow / below;
            double meanAbove = (sumAll - sumBelow) / above;
            double between = (double) below * above * (meanBelow - meanAbove) * (meanBelow - meanAbove);
            if (between > best) {
                best = between;
                threshold = t + 1;
            }
        }
        return threshold;
    }

    /**
     * Clears long horizontal and vertical dark runs: table rules and frames. Left in, they join the
     * glyphs of a whole row or column into one blob. Runs are found on the original mask and cleared
     * afterwards, so a rule crossing another is removed in both directions.
     */
    private static void removeRules(boolean[] dark, int w, int h) {
        int minH = Math.max(20, (int) (w * RULE_FRACTION));
        int minV = Math.max(20, (int) (h * RULE_FRACTION));
        boolean[] rule = new boolean[dark.length];
        for (int y = 0; y < h; y++) {
            int start = -1;
            for (int x = 0; x <= w; x++) {
                boolean d = x < w && dark[y * w + x];
                if (d && start < 0) {
                    start = x;
                } else if (!d && start >= 0) {
                    if (x - start >= minH) {
                        for (int k = start; k < x; k++) {
                            rule[y * w + k] = true;
                        }
                    }
                    start = -1;
                }
            }
        }
        for (int x = 0; x < w; x++) {
            int start = -1;
            for (int y = 0; y <= h; y++) {
                boolean d = y < h && dark[y * w + x];
                if (d && start < 0) {
                    start = y;
                } else if (!d && start >= 0) {
                    if (y - start >= minV) {
                        for (int k = start; k < y; k++) {
                            rule[k * w + x] = true;
                        }
                    }
                    start = -1;
                }
            }
        }
        for (int i = 0; i < dark.length; i++) {
            if (rule[i]) {
                dark[i] = false;
            }
        }
    }

    /** Boxes {minX, minY, maxX, maxY} of the 8-connected blobs that are glyph-sized or word-sized. */
    static List<int[]> glyphBoxes(boolean[] dark, int w, int h) {
        int maxSide = (int) (Math.max(w, h) * MAX_BLOB_FRACTION);
        boolean[] seen = new boolean[dark.length];
        int[] stack = new int[dark.length];
        List<int[]> boxes = new ArrayList<>();
        for (int start = 0; start < dark.length; start++) {
            if (!dark[start] || seen[start]) {
                continue;
            }
            int top = 0;
            stack[top++] = start;
            seen[start] = true;
            int count = 0;
            int minX = w;
            int minY = h;
            int maxX = -1;
            int maxY = -1;
            while (top > 0) {
                int p = stack[--top];
                int x = p % w;
                int y = p / w;
                count++;
                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x);
                minY = Math.min(minY, y);
                maxY = Math.max(maxY, y);
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx;
                        int ny = y + dy;
                        if (nx >= 0 && ny >= 0 && nx < w && ny < h) {
                            int q = ny * w + nx;
                            if (dark[q] && !seen[q]) {
                                seen[q] = true;
                                stack[top++] = q;
                            }
                        }
                    }
                }
            }
            if (count >= MIN_BLOB_PIXELS && maxX - minX < maxSide && maxY - minY < maxSide) {
                boxes.add(new int[]{minX, minY, maxX, maxY});
            }
        }
        return boxes;
    }

    /** One vote per blob that has evidence: true for lines across the image, false for lines down it. */
    static List<Boolean> votes(List<int[]> boxes) {
        double thickness = medianThickness(boxes);
        int cell = MAX_NEIGHBOUR_GAP * 2;
        Map<Long, List<int[]>> grid = new HashMap<>();
        for (int[] b : boxes) {
            grid.computeIfAbsent(key(centreX(b) / cell, centreY(b) / cell), k -> new ArrayList<>()).add(b);
        }
        List<Boolean> out = new ArrayList<>(boxes.size());
        for (int[] b : boxes) {
            int bw = b[2] - b[0] + 1;
            int bh = b[3] - b[1] + 1;
            if (bw >= MERGED_ASPECT * bh && bw >= MERGED_LENGTH * thickness) {
                out.add(true);
                continue;
            }
            if (bh >= MERGED_ASPECT * bw && bh >= MERGED_LENGTH * thickness) {
                out.add(false);
                continue;
            }
            int gapAcross = Integer.MAX_VALUE; // to the nearest blob on the same line, if lines run across
            int gapDown = Integer.MAX_VALUE;   // to the nearest blob on the same line, if lines run down
            int cx = centreX(b) / cell;
            int cy = centreY(b) / cell;
            for (int gy = cy - 1; gy <= cy + 1; gy++) {
                for (int gx = cx - 1; gx <= cx + 1; gx++) {
                    for (int[] o : grid.getOrDefault(key(gx, gy), List.of())) {
                        if (o == b) {
                            continue;
                        }
                        if (overlap(b[1], b[3], o[1], o[3]) >= MIN_OVERLAP) {
                            gapAcross = Math.min(gapAcross, Math.max(0, Math.max(o[0] - b[2], b[0] - o[2])));
                        }
                        if (overlap(b[0], b[2], o[0], o[2]) >= MIN_OVERLAP) {
                            gapDown = Math.min(gapDown, Math.max(0, Math.max(o[1] - b[3], b[1] - o[3])));
                        }
                    }
                }
            }
            int best = Math.min(gapAcross, gapDown);
            if (best <= MAX_NEIGHBOUR_GAP && gapAcross != gapDown) {
                out.add(gapAcross < gapDown);
            }
        }
        return out;
    }

    /** Overlap of two intervals as a share of the shorter one. */
    private static double overlap(int a0, int a1, int b0, int b1) {
        int common = Math.min(a1, b1) - Math.max(a0, b0) + 1;
        return common <= 0 ? 0 : (double) common / Math.min(a1 - a0 + 1, b1 - b0 + 1);
    }

    /** Median of each blob's shorter side: the stroke-and-glyph scale of the image. */
    private static double medianThickness(List<int[]> boxes) {
        if (boxes.isEmpty()) {
            return 0;
        }
        int[] sides = boxes.stream().mapToInt(b -> Math.min(b[2] - b[0], b[3] - b[1]) + 1).sorted().toArray();
        return sides[sides.length / 2];
    }

    private static int centreX(int[] b) {
        return (b[0] + b[2]) / 2;
    }

    private static int centreY(int[] b) {
        return (b[1] + b[3]) / 2;
    }

    private static long key(int gx, int gy) {
        return ((long) gx << 32) ^ (gy & 0xFFFFFFFFL);
    }
}
